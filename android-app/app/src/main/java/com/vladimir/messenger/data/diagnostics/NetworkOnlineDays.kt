package com.vladimir.messenger.data.diagnostics

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Учёт онлайна сети: ПИК «в сети» и «на связи» за каждые местные сутки.
 *
 * Владелец 2026-12-24: «начал вести статистику о сколько подключённых устройств
 * в сети онлайн… В логах надо добавить чтобы фиксировал максимальное онлайн
 * подключёных в эти сутки. Не общее количество а самая большая цифра в эти
 * сутки. Чтобы с логов можно было статистику снять хотя бы за последний месяц
 * хотя можно и чтобы за всё время копились данные».
 *
 * Здесь живут две метрики, обе — пик за сутки, никогда не сумма:
 *  * «в сети» — сколько соседей телефон считает в сети прямо сейчас
 *    (`PresenceRecovery.publishGauges`, тот же датчик, что «сейчас «в сети»»
 *    в разделе [присутствие]);
 *  * «на связи» — `connected_peers` ядра (сколько узлов подключено, тот же
 *    датчик, что «пиров N» в [сводка] и «N на связи» в настройках).
 *
 * Хранение: файл во внутреннем каталоге приложения, по строке на сутки.
 * Сутки копятся ЗА ВСЁ ВРЕМЯ (≈60 байт в сутки — 20 КиБ за год), отчёт
 * показывает последний месяц (см. [OnlineDaysReportStrings]). Запись идёт
 * только когда пик суток вырос — редкая операция, поэтому диск не тревожится
 * каждые 5 секунд.
 *
 * Приватность: в файле и в отчёте только числа и даты — ни узлов, ни имён,
 * ни адресов.
 */

/** Пик одних местных суток. */
data class OnlineDayPeak(
    /** Местные сутки в виде «2026-12-24». */
    val dayKey: String,
    /** Максимум «в сети» за сутки (0 — не наблюдался). */
    val presenceMax: Long,
    /** Когда пик «в сети» был достигнут впервые (0 — не было). */
    val presenceAtMs: Long,
    /** Максимум «на связи» за сутки (0 — не наблюдался). */
    val connectedMax: Long,
    /** Когда пик «на связи» был достигнут впервые (0 — не было). */
    val connectedAtMs: Long,
)

/** Снимок накопленной статистики для раздела отчёта. */
data class OnlineDaysSnapshot(
    /** Сегодняшние сутки; null — сегодня ещё не было ни одного замера. */
    val today: OnlineDayPeak?,
    /** Ключ сегодняшних суток («2026-12-24»). */
    val todayKey: String,
    /** Первые сутки в копилке («копится с …»); null — копилка пуста. */
    val firstDayKey: String?,
    /** Сутки с максимальным «в сети» за всё время наблюдения; null — нет данных. */
    val allTimePresence: OnlineDayPeak?,
    /** Сутки с максимальным «на связи» за всё время наблюдения; null — нет данных. */
    val allTimeConnected: OnlineDayPeak?,
    /** Последние сутки, новые сверху (для отчёта). */
    val recent: List<OnlineDayPeak>,
    /** Сколько всего суток в копилке. */
    val totalDays: Int,
)

/**
 * Чистая накопилка суточных пиков: без Android и без диска, поэтому
 * проверяется JVM-тестами напрямую. Сутки — по местному времени телефона,
 * как их считает владелец («21.12.26»).
 */
class OnlineDaysBook(private val zone: TimeZone = TimeZone.getDefault()) {

    private val days = sortedMapOf<String, OnlineDayPeak>()

    /** Отметить «в сети»; true — пик суток обновился (нужна запись на диск). */
    fun recordPresence(online: Long, atMs: Long): Boolean = record(atMs, presence = online, connected = null)

    /** Отметить «на связи»; true — пик суток обновился (нужна запись на диск). */
    fun recordConnected(connected: Long, atMs: Long): Boolean = record(atMs, presence = null, connected = connected)

    private fun record(atMs: Long, presence: Long?, connected: Long?): Boolean {
        if (atMs <= 0L) return false
        val presenceValue = presence?.coerceAtLeast(0L)
        val connectedValue = connected?.coerceAtLeast(0L)
        if ((presenceValue ?: 0L) <= 0L && (connectedValue ?: 0L) <= 0L) return false
        val key = dayKey(atMs, zone)
        val old = days[key]
        var changed = false
        var presenceMax = old?.presenceMax ?: 0L
        var presenceAt = old?.presenceAtMs ?: 0L
        var connectedMax = old?.connectedMax ?: 0L
        var connectedAt = old?.connectedAtMs ?: 0L
        if (presenceValue != null && presenceValue > presenceMax) {
            presenceMax = presenceValue
            presenceAt = atMs
            changed = true
        }
        if (connectedValue != null && connectedValue > connectedMax) {
            connectedMax = connectedValue
            connectedAt = atMs
            changed = true
        }
        if (!changed) return false
        days[key] = OnlineDayPeak(key, presenceMax, presenceAt, connectedMax, connectedAt)
        return true
    }

    /** Снимок для отчёта. */
    fun snapshot(nowMs: Long): OnlineDaysSnapshot {
        val todayKey = dayKey(nowMs, zone)
        val all = days.values.toList() // по возрастанию ключа
        return OnlineDaysSnapshot(
            today = days[todayKey],
            todayKey = todayKey,
            firstDayKey = all.firstOrNull()?.dayKey,
            allTimePresence = all.filter { it.presenceMax > 0L }.maxByOrNull { it.presenceMax },
            allTimeConnected = all.filter { it.connectedMax > 0L }.maxByOrNull { it.connectedMax },
            recent = all.takeLast(RECENT_DAYS).reversed(),
            totalDays = all.size,
        )
    }

    /** Строка файла: по строке на сутки, поля через «|». */
    fun encode(): String = buildString {
        for (day in days.values) {
            append(day.dayKey)
            append('|').append(day.presenceMax)
            append('|').append(day.presenceAtMs)
            append('|').append(day.connectedMax)
            append('|').append(day.connectedAtMs)
            append('\n')
        }
    }

    /**
     * Загрузка файла поверх того, что уже накоплено в памяти: максимумы
     * объединяются, поэтому поздний `attach` не теряет утренние замеры.
     * Битая строка пропускается — копилка не должна падать из-за одного
     * повреждённого файла. Возвращает число разобранных суток.
     */
    fun decodeInto(text: String): Int {
        var parsed = 0
        for (line in text.lineSequence()) {
            val parts = line.trim().split('|')
            if (parts.size != 5) continue
            val key = parts[0]
            if (!validDayKey(key)) continue
            val presenceMax = parts[1].toLongOrNull()?.coerceAtLeast(0L) ?: continue
            val presenceAt = parts[2].toLongOrNull()?.coerceAtLeast(0L) ?: continue
            val connectedMax = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: continue
            val connectedAt = parts[4].toLongOrNull()?.coerceAtLeast(0L) ?: continue
            val old = days[key]
            days[key] = OnlineDayPeak(
                dayKey = key,
                presenceMax = maxOf(old?.presenceMax ?: 0L, presenceMax),
                presenceAtMs = if (presenceMax > (old?.presenceMax ?: 0L)) presenceAt else (old?.presenceAtMs ?: 0L),
                connectedMax = maxOf(old?.connectedMax ?: 0L, connectedMax),
                connectedAtMs = if (connectedMax > (old?.connectedMax ?: 0L)) connectedAt else (old?.connectedAtMs ?: 0L),
            )
            parsed += 1
        }
        return parsed
    }

    companion object {
        /** Сколько последних суток показывать в отчёте (месяц с запасом). */
        const val RECENT_DAYS = 31

        private val DAY_KEY = Regex("\\d{4}-\\d{2}-\\d{2}")

        /** Настоящие сутки, а не «2026-99-99»: строгий разбор даты. */
        fun validDayKey(key: String): Boolean {
            if (!DAY_KEY.matches(key)) return false
            val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            format.isLenient = false
            return runCatching { format.parse(key) }.getOrNull() != null
        }

        /** Ключ местных суток: «2026-12-24». */
        fun dayKey(atMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
            val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            format.timeZone = zone
            return format.format(Date(atMs))
        }
    }
}

/**
 * Общая на процесс копилка суточных пиков с файлом на диске.
 *
 * Хуки записи: [com.vladimir.messenger.service.PresenceRecovery.publishGauges]
 * («в сети», каждый цикл уборки присутствия) и
 * [com.vladimir.messenger.data.RustBridge.connectedPeers] («на связи», живой
 * опрос ядра раз в 5 секунд). Оба вызова дешёвые: диск трогается только когда
 * пик суток вырос.
 */
object NetworkOnlineDays {

    private const val FILE_NAME = "network_online_days_v1"

    private val lock = Any()
    private val book = OnlineDaysBook()
    private var file: File? = null
    private var loaded = false
    private var writeQueued = false

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "apu-online-days").apply { isDaemon = true }
    }

    /**
     * Подключить файл; вызывается из MessengerApplication.onCreate с `filesDir`.
     * Принимает File, а не Context: файл чистый (без Android), поэтому его
     * компилирует и гоняет runner-харнесс check-chat-history.sh.
     */
    fun attach(filesDir: File) {
        synchronized(lock) {
            if (file == null) file = File(filesDir, FILE_NAME)
            ensureLoadedLocked()
        }
    }

    /** «В сети» по датчику PresenceRecovery; безопасно звать откуда угодно. */
    fun notePresence(online: Long, atMs: Long) = record { book.recordPresence(online, atMs) }

    /** «На связи» по connected_peers ядра; безопасно звать откуда угодно. */
    fun noteConnected(connected: Long, atMs: Long) = record { book.recordConnected(connected, atMs) }

    /** Снимок для отчёта «Логи»; работает и без attach — тогда копилка пуста. */
    fun snapshot(nowMs: Long): OnlineDaysSnapshot = synchronized(lock) { book.snapshot(nowMs) }

    private inline fun record(change: () -> Boolean) {
        val changed: Boolean
        synchronized(lock) {
            ensureLoadedLocked()
            changed = change()
            if (changed) queueWriteLocked()
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val target = file ?: return
        loaded = true
        runCatching {
            if (target.isFile) book.decodeInto(target.readText(Charsets.UTF_8))
        }
        // Битая копия не должна мешать: разобранные сутки уже в памяти.
    }

    private fun queueWriteLocked() {
        val target = file ?: return // до attach копим в памяти, файл подключится позже
        if (writeQueued) return
        writeQueued = true
        writer.execute {
            val text: String
            synchronized(lock) {
                writeQueued = false
                text = book.encode()
            }
            // best-effort: сбой записи не должен ронять присутствие или отчёт;
            // в памяти данные остаются и запишутся при следующем росте пика.
            runCatching {
                val tmp = File(target.parentFile, target.name + ".tmp")
                tmp.writeText(text, Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    target.writeText(text, Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }
}
