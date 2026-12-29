package com.vladimir.messenger.data.diagnostics

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

enum class DiagnosticPhase { PROCESS_START, SERVICE_START, CORE_READY, SERVICE_STOP, FOREGROUND, BACKGROUND }

/** Only fixed phases/times and numeric storage baselines are persisted, never correlation IDs. */
object OperationalDiagnostics {
    val tracker = OperationalHealthTracker(
        clock = { SystemClock.uptimeMillis() },
        goodputListener = { incoming, bps -> noteGoodput(incoming, bps) },
    )

    /**
     * Человеку и в отчёт: приложение подняли будильником после того, как
     * его закрыли. Без этой строки «письмо пришло с задержкой» никак не
     * отличить от «доставка не работала» — а именно это владелец и просил
     * сделать «как в Телеграмме» (2026-10-28).
     */
    fun recordWake(lastAliveMs: Long, nowMs: Long) {
        val minutes = if (lastAliveMs > 0L) ((nowMs - lastAliveMs) / 60_000L).coerceAtLeast(0L) else 0L
        runCatching {
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics
                .record("delivery", "служба поднята будильником после простоя ${minutes} мин")
        }
    }
    val wake = WakeHoldTracker()
    val callWake = WakeHoldTracker()
    val multicast = WakeHoldTracker()
    private val lock = Any()
    private var file: AtomicFile? = null
    private val phases = ArrayDeque<Pair<DiagnosticPhase, Long>>()
    private var baselineAt: Long? = null
    private var baselineBytes: Long? = null
    private var baselineLiveRows: Long? = null
    private var baselineExpiredRows: Long? = null
    // Последний посчитанный goodput файлов (диаг 2026-12-26, п. C): без него
    // короткий процесс показывал -1 при живых накопительных счётчиках.
    // Выживание после убийства/перезагрузки (диаг пункт X): счётчики живут
    // в том же журнале, потому что счётчики трекера умирают вместе с процессом.
    private var processStarts = 0L
    private var bootCount = 0L
    private var bootLastAtMs = 0L
    private var replacedCount = 0L
    private var replacedLastAtMs = 0L
    private var deadGapCount = 0L
    private var deadGapLastMs = 0L
    private var deadGapMaxMs = 0L
    private var deadGapLastAtMs = 0L
    private var goodputInBps: Long? = null
    private var goodputInAtMs: Long? = null
    private var goodputOutBps: Long? = null
    private var goodputOutAtMs: Long? = null
    /** Дольше этого без пульса службы (и без плановой остановки) — провал. */
    private const val DEAD_GAP_THRESHOLD_MS = 15L * 60_000L
    private val latestWrite = AtomicReference<String?>()
    private val writing = AtomicBoolean()
    private val writer by lazy { Executors.newSingleThreadExecutor { Thread(it, "apu-health-journal").apply { isDaemon = true } } }
    @Volatile private var persistence = "not_installed"

    fun install(context: Context) {
        synchronized(lock) {
            if (file != null) return
            file = AtomicFile(File(context.noBackupFilesDir, "operational-health-v1.json"))
            persistence = "ready"
            runCatching {
                val source = file!!.baseFile
                val json = JSONObject(file!!.openRead().use { input ->
                    require(source.length() <= 32768)
                    readBoundedDiagnosticText(input, 32768)
                })
                val history = json.optJSONArray("phases") ?: JSONArray()
                require(history.length() <= 64)
                for (i in 0 until history.length()) {
                    val item = history.getJSONObject(i)
                    val phase = runCatching { DiagnosticPhase.valueOf(item.getString("phase")) }.getOrNull() ?: continue
                    phases.addLast(phase to item.getLong("at"))
                }
                if (json.has("baselineAt")) {
                    baselineAt = json.getLong("baselineAt")
                    baselineBytes = json.getLong("baselineBytes")
                    baselineLiveRows = json.optLong("baselineLive", -1).takeIf { it >= 0 }
                    baselineExpiredRows = json.optLong("baselineExpired", -1).takeIf { it >= 0 }
                }
                if (json.has("goodputIn")) {
                    goodputInBps = json.getLong("goodputIn")
                    goodputInAtMs = json.optLong("goodputInAt", 0L).takeIf { it > 0L }
                    goodputOutBps = json.optLong("goodputOut", -1L).takeIf { it >= 0L }
                    goodputOutAtMs = json.optLong("goodputOutAt", 0L).takeIf { it > 0L }
                }
                if (json.has("survivalStarts")) {
                    processStarts = json.optLong("survivalStarts", 0L)
                    bootCount = json.optLong("bootCount", 0L)
                    bootLastAtMs = json.optLong("bootAt", 0L)
                    replacedCount = json.optLong("replacedCount", 0L)
                    replacedLastAtMs = json.optLong("replacedAt", 0L)
                    deadGapCount = json.optLong("deadGapCount", 0L)
                    deadGapLastMs = json.optLong("deadGapLast", 0L)
                    deadGapMaxMs = json.optLong("deadGapMax", 0L)
                    deadGapLastAtMs = json.optLong("deadGapAt", 0L)
                }
            }.onFailure {
                val target = file!!.baseFile
                if (target.exists() || File(target.path + ".bak").exists()) {
                    phases.clear(); baselineAt = null; baselineBytes = null; persistence = "read_failed"
                }
            }
            // install() доходит сюда один раз на процесс (guard выше): это и
            // есть долговечный счётчик запусков процесса.
            processStarts += 1
            if (file != null) queueWriteLocked()
        }
        phase(DiagnosticPhase.PROCESS_START)
    }

    fun noteGoodput(incoming: Boolean, bps: Long) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (incoming) {
                goodputInBps = bps; goodputInAtMs = now
            } else {
                goodputOutBps = bps; goodputOutAtMs = now
            }
            if (file != null) queueWriteLocked()
        }
    }

    /**
     * Приёмник получил BOOT_COMPLETED ([replaced] = false) или
     * MY_PACKAGE_REPLACED (true). Долговечный факт: после перезагрузки из
     * отчёта видно, сработал ли подъём вообще, а не только «писем нет».
     */
    fun noteBootReceived(replaced: Boolean) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (replaced) {
                replacedCount += 1; replacedLastAtMs = now
            } else {
                bootCount += 1; bootLastAtMs = now
            }
            if (file != null) queueWriteLocked()
        }
    }

    /**
     * Старт процесса: если прошлый процесс в последний раз пульсировал
     * ([lastAliveMs] из DeliveryAssurance) больше порога назад и его конец
     * не был плановой остановкой ([plannedStopAtMs] позже пульса), значит,
     * приложение было мёртвым дольше, чем сторожу нужно на подъём, — считаем
     * «мёртвым провалом». Чистый push-режим без постоянной службы сюда не
     * попадает: там остановок без пульсов нет, а сон помечается плановым.
     */
    fun noteSurvivalCheck(lastAliveMs: Long, plannedStopAtMs: Long, nowMs: Long) {
        if (lastAliveMs <= 0L) return
        if (plannedStopAtMs > lastAliveMs) return
        val gapMs = nowMs - lastAliveMs
        if (gapMs <= DEAD_GAP_THRESHOLD_MS) return
        synchronized(lock) {
            deadGapCount += 1
            deadGapLastMs = gapMs
            if (gapMs > deadGapMaxMs) deadGapMaxMs = gapMs
            deadGapLastAtMs = nowMs
            if (file != null) queueWriteLocked()
        }
        runCatching {
            TransferDiagnostics.record(
                "delivery",
                "обнаружен мёртвый провал: приложение не работало ${gapMs / 60_000L} мин, сторож не поднял",
            )
        }
    }

    /** Последний durable-goodput как (байты/сек, epoch-ms записи). */
    fun lastGoodput(incoming: Boolean): Pair<Long, Long>? = synchronized(lock) {
        val bps = if (incoming) goodputInBps else goodputOutBps
        val at = if (incoming) goodputInAtMs else goodputOutAtMs
        if (bps == null || at == null) null else bps to at
    }

    fun phase(phase: DiagnosticPhase) {
        synchronized(lock) {
            if (file == null) return
            phases.addLast(phase to System.currentTimeMillis())
            while (phases.size > 64) phases.removeFirst()
            queueWriteLocked()
        }
    }

    fun storageTrend(storage: RelayStorageDiagnostics): String = synchronized(lock) {
        val current = storage.stores.firstOrNull { !it.legacy && it.status == "ready" }
            ?: return@synchronized "storage_trend=unavailable (partial/missing audit)\n"
        val bytes = current.dbBytes + current.walBytes + current.shmBytes
        val full = current.tables.all { it.totalRows != null && it.expiredTotalRows != null && it.expiredTotalRows <= it.totalRows && it.status == "ready" }
        val expired = if (full) current.tables.sumOf { it.expiredTotalRows!! } else null
        val live = if (full) current.tables.sumOf { it.totalRows!! - it.expiredTotalRows!! } else null
        val now = System.currentTimeMillis()
        val output = "[динамика хранилища]\n" +
            "baseline_age_ms=${baselineAt?.let { (now - it).coerceAtLeast(0) } ?: -1} · physical_delta_bytes=${baselineBytes?.let { bytes - it } ?: "unknown"}\n" +
            "live_rows_delta=${if (live != null && baselineLiveRows != null) live - baselineLiveRows!! else "unknown"} · expired_rows_delta=${if (expired != null && baselineExpiredRows != null) expired - baselineExpiredRows!! else "unknown"}\n" +
            "Сравнение current SQLite/WAL/SHM с прошлым успешным отчётом, не суточная скорость и не причина удаления. Отрицательные дельты допустимы.\n"
        baselineAt = now; baselineBytes = bytes; baselineLiveRows = live; baselineExpiredRows = expired
        if (file != null) queueWriteLocked()
        output
    }

    fun wakeReport(): String {
        val now = SystemClock.elapsedRealtime()
        val core = wake.snapshot(now)
        val call = callWake.snapshot(now)
        val mdns = multicast.snapshot(now)
        return buildString {
            appendLine("[энергия и фон]")
            appendLine("core_wake_acquisitions=${core.first} · core_wake_timed_upper_ms=${core.second}")
            appendLine("call_wake_acquisitions=${call.first} · call_wake_timed_upper_ms=${call.second}")
            appendLine("wifi_multicast_acquisitions=${mdns.first} · wifi_multicast_held_ms=${mdns.second}")
            appendLine("Учитываются только успешные acquire/release и таймаут в этом процессе; это верхняя оценка удержания CPU/Wi-Fi multicast, не измерение мА·ч батареи.")
        }
    }

    fun journalReport(): String = synchronized(lock) {
        val now = System.currentTimeMillis()
        buildString {
            appendLine("[устойчивый журнал фаз]")
            appendLine("phase_journal=$persistence · max_entries=64 · max_read_bytes=32768 · local_only=true")
            for ((phase, at) in phases) appendLine("phase=${phase.name.lowercase()} · ago_ms=${(now - at).coerceAtLeast(0)}")
            if (processStarts > 0L || bootCount > 0L || replacedCount > 0L || deadGapCount > 0L) {
                appendLine("survival: запусков_процесса=$processStarts · загрузок_телефона(boot_completed)=$bootCount · обновлений_приложения(package_replaced)=$replacedCount")
                if (bootLastAtMs > 0L) appendLine("последняя_загрузка_телефона: ${DiagnosticsReport.formatDuration((now - bootLastAtMs).coerceAtLeast(0L))} назад")
                if (replacedLastAtMs > 0L) appendLine("последнее_обновление_приложения: ${DiagnosticsReport.formatDuration((now - replacedLastAtMs).coerceAtLeast(0L))} назад")
                appendLine("мёртвые_провалы(>15 мин без службы и без плановой остановки)=$deadGapCount · последний=${DiagnosticsReport.formatDuration(deadGapLastMs)} · максимум=${DiagnosticsReport.formatDuration(deadGapMaxMs)}")
                appendLine("Провал = процесс убили, телефон выключили или приложение остановили вручную, и подъём по будильнику/загрузке не сработал за 15 минут. Плановая остановка в push-режиме провалом не считается; до первой разблокировки после перезагрузки приложение молчит по ограничению Android (данные закрыты).")
            }
            appendLine("главный поток: ${MainStallWatchdog.reportLine()}")
            appendLine("AtomicFile + coalesced writer; последнее событие перед убийством может не сохраниться. В фазах нет трасс и идентификаторов; в строке главного потока — только имена классов/методов стека.")
        }
    }

    private fun queueWriteLocked() {
        val json = JSONObject().put("phases", JSONArray().apply {
            phases.forEach { (phase, at) -> put(JSONObject().put("phase", phase.name).put("at", at)) }
        })
        if (baselineAt != null) json.put("baselineAt", baselineAt).put("baselineBytes", baselineBytes)
            .put("baselineLive", baselineLiveRows ?: -1).put("baselineExpired", baselineExpiredRows ?: -1)
        goodputInBps?.let { json.put("goodputIn", it).put("goodputInAt", goodputInAtMs ?: 0L) }
        goodputOutBps?.let { json.put("goodputOut", it).put("goodputOutAt", goodputOutAtMs ?: 0L) }
        if (processStarts > 0L) json.put("survivalStarts", processStarts)
        if (bootCount > 0L) json.put("bootCount", bootCount).put("bootAt", bootLastAtMs)
        if (replacedCount > 0L) json.put("replacedCount", replacedCount).put("replacedAt", replacedLastAtMs)
        if (deadGapCount > 0L) json.put("deadGapCount", deadGapCount).put("deadGapLast", deadGapLastMs).put("deadGapMax", deadGapMaxMs).put("deadGapAt", deadGapLastAtMs)
        latestWrite.set(json.toString())
        scheduleWrite()
    }
    private fun scheduleWrite() {
        if (!writing.compareAndSet(false, true)) return
        writer.execute {
            try {
                while (true) {
                    val body = latestWrite.getAndSet(null) ?: break
                    val target = synchronized(lock) { file } ?: break
                    var stream: java.io.FileOutputStream? = null
                    try {
                        stream = target.startWrite()
                        target.baseFile.parentFile?.mkdirs()
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        check(bytes.size <= 32768)
                        stream.write(bytes)
                        target.finishWrite(stream)
                    } catch (_: Exception) { stream?.let { target.failWrite(it) }; persistence = "write_failed" }
                }
            } finally {
                writing.set(false)
                if (latestWrite.get() != null) scheduleWrite()
            }
        }
    }
}
