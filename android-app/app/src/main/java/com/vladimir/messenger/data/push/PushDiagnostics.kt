package com.vladimir.messenger.data.push

import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.diagnostics.PushPhase
import com.vladimir.messenger.data.diagnostics.PushRegisterReason
import com.vladimir.messenger.data.diagnostics.PushSnapshot
import com.vladimir.messenger.data.diagnostics.PushWakeOutcome

/**
 * The smallest possible record of what the push path did, so a report from a
 * phone can answer "did a signal arrive at all?" without a cable and logcat.
 *
 * This exists because a two-phone test failed with a report that mentioned
 * nothing about push: reception was off in that build and every inbound
 * callback returned before writing anything, so the absence of evidence looked
 * exactly like a quiet, healthy app. A feature that can be silently absent must
 * say so in the report.
 *
 * What is stored (plain preferences, no encryption needed because nothing here
 * is secret): counters, timestamps and fixed enum names. What is never stored: a
 * token, a fingerprint, a route, a peer id, a node id, a chat id, message text or
 * an exception message. A route is a capability digest and a token addresses
 * this installation; neither belongs in a file the owner may share.
 *
 * Every write is best effort. Diagnostics must never be the reason delivery
 * fails, so a broken preferences file degrades to "no counters" and nothing else.
 */
object PushDiagnostics {

    private const val FILE = "apu_push_diag_v1"
    private const val TAG = "PushDiagnostics"

    fun noteReception(enabled: Boolean) = write(if (enabled) "receive=1" else "receive=0")

    fun noteRegistration(phase: PushPhase) = write(
        "phase=${phase.name}",
        "lastRegisterAt=${System.currentTimeMillis()}",
    )

    /**
     * Why the last registration pass ended where it did.
     *
     * A phase alone named three different illnesses with one word: `failed`
     * covered a service refusal, an unreachable network and an unprepared
     * exchange key, and the report's hint listed all three at once - which
     * answers none of them. Only a fixed name from [PushRegisterReason] is
     * stored, so the snapshot stays as private as the rest of this file.
     */
    fun noteRegistrationReason(reason: PushRegisterReason) = write("regReason=${reason.name}")

    /**
     * Чем именно отказало локальное хранилище регистрации.
     *
     * `STORAGE_UNAVAILABLE` читался одинаково и когда кончалось место, и когда
     * отзывался ключ защиты, и когда база не открывалась — а чинятся эти три
     * случая по-разному. Пишется только фиксированный код из
     * `PushRegistrationStore`: текст исключения уносить в отчёт нельзя.
     */
    fun noteStorageReason(code: String) = write("storageReason=${code.take(24)}")

    fun noteSignal(accepted: Boolean) = write(
        if (accepted) "signals=+1" else "signalsRejected=+1",
        "lastSignalAt=${System.currentTimeMillis()}",
    )

    fun noteWake(wake: PushWakeOutcome) {
        // «Попытка» и «реальный вызов в службу» — разные числа: попыткой считается
        // и отказ по бюджету, который до сети не доходит. Без второго числа
        // 30 722 читаются как поток запросов, хотя большая часть погашена
        // ограничителем (отчёты server7/server10, 2026-12-18).
        val updates = mutableListOf("wakeAttempts=+1")
        if (wake == PushWakeOutcome.ACCEPTED || wake == PushWakeOutcome.UNAVAILABLE) {
            updates += "wakeNetwork=+1"
        }
        updates += "lastWake=${wake.name}"
        updates += "lastWakeAt=${System.currentTimeMillis()}"
        write(*updates.toTypedArray())
    }

    /**
     * A signal found a live engine and nudged it in place.
     *
     * Recorded apart from the worker counter, because the two answers are
     * different diagnoses: "nudged now" means the message should arrive in
     * seconds, "went to the worker" means the phone was dead and the scheduler
     * decides when it looks.
     */
    fun noteInProcessWake() = write("inProcessWakeAt=${System.currentTimeMillis()}")

    /** A signal had no live engine, so the bounded worker was scheduled instead. */
    fun noteWorkerWake() = write("workerWakeAt=${System.currentTimeMillis()}")

    /**
     * Why no provider token could be obtained. A fixed code name from
     * [PushTokenErrorCode]; never a message, a token or a project id.
     */
    fun noteTokenError(code: String) = write("tokenError=${code.take(40)}")

    fun noteInbox(pending: String) = write("inbox=$pending")

    /**
     * Whether the public health route answered, and when it was asked.
     *
     * The timestamp is part of the record, not decoration: the probe ran once at
     * process start, so an unreachable answer printed hours later contradicted a
     * successful registration and read as "the service is down" when it was only
     * "the first seconds of the process were bad".
     */
    fun noteEndpoint(reachable: Boolean) = write(
        "endpoint=${if (reachable) "ok" else "no"}",
        "endpointAt=${System.currentTimeMillis()}",
    )

    /**
     * The service took a wake request. Not delivery: only that the queue accepted
     * the capability. Kept apart from the attempt counter so "30 attempts" stops
     * reading like "30 requests left the phone".
     */
    fun noteWakeAccepted() = write("lastWakeAcceptedAt=${System.currentTimeMillis()}")

    /** Counts outbound push wake attempts initiated for groups and channels (no ids stored). */
    fun noteGroupWake(accepted: Boolean) = if (accepted) {
        write("groupWakeAttempts=+1", "groupWakeAccepted=+1")
    } else {
        write("groupWakeAttempts=+1")
    }

    /**
     * A recovery trigger fired: start, restored network or a mailbox `403`.
     *
     * Without this line the report cannot tell a healthy quiet route from one
     * that was silently dead for a month. `фаза=registered` is a LOCAL phase;
     * the server may have expired the route long ago, and nothing in the older
     * report contradicted it. Only fixed names are stored: no host, no route.
     */
    fun noteRecoveryTrigger(trigger: String) = write(
        "recovery=+1",
        "lastRecovery=${trigger.take(16)}",
        "lastRecoveryAt=${System.currentTimeMillis()}",
    )

    /** Fixed vocabulary only: never an exception message, never a path. */
    fun noteError(kind: String) = write("lastError=${kind.take(40)}")

    /**
     * Why our own epoch announcement did or did not leave the phone.
     *
     * `эпох_собеседников=0` on both phones used to be the whole story: the
     * announcement is the address of every wake, and nothing in the report said
     * whether it was never sent, sent and lost, or refused on arrival. Only fixed
     * names are stored: no peer, no epoch, no route, no host.
     */
    fun noteEpochOffer(overMessage: Boolean, overMailbox: Boolean, blockedReason: String?) = write(
        when {
            overMessage -> "epochOfferMessage=+1"
            overMailbox -> "epochOfferMailbox=+1"
            else -> "epochOfferBlocked=+1"
        },
        "lastEpochOffer=${(blockedReason ?: "ready").take(24)}",
        "epochOfferAt=${System.currentTimeMillis()}",
    )

    /** What happened to a correspondent's announcement on this phone. */
    fun noteEpochImport(applied: Boolean, reason: String, duplicate: Boolean = false) = write(
        when {
            // Повтор уже принятой эпохи — не новое принятие. В отчёте 536 стояло
            // «принято=105» при пяти собеседниках: считать их одним числом значит
            // показывать обмен, которого не было (владелец 2026-11-18).
            duplicate -> "epochImportDuplicate=+1"
            applied -> "epochImportApplied=+1"
            else -> "epochImportRejected=+1"
        },
        "lastEpochImport=${reason.take(24)}",
        "epochImportAt=${System.currentTimeMillis()}",
    )

    /**
     * Объявление эпохи не ушло: у пары ещё нет строки чата, а обычный путь ядра
     * (единственный, который переживает заморозку) без неё недоступен.
     */
    fun noteEpochNoChat() = write("epochOfferNoChat=+1")

    /**
     * Мы попросили собеседника прислать его эпоху.
     *
     * Отдельный счётчик, потому что «эпохи нет» и «эпоху просили, ответа нет» —
     * разные диагнозы: первое лечится перепиской, второе — обычно тем, что на
     * том телефоне старая сборка.
     */
    fun noteEpochRequest() = write(
        "epochRequests=+1",
        "epochRequestAt=${System.currentTimeMillis()}",
    )

    /**
     * Просьба об эпохе НЕ ушла: окно на пару ещё не истекло.
     *
     * Отдельное число от [noteEpochRequest], потому что это ответ на другой
     * вопрос. «Просили 421 раз» — это сколько кадров ушло. «Придержали 1800
     * раз» — сколько пустых попыток ограничитель погасил на месте, то есть
     * сколько раз телефон чуть снова не начал тот же круг. Без второго числа
     * ограничитель невозможно проверить по отчёту: снаружи он выглядит просто
     * как «просьб стало меньше».
     */
    fun noteEpochRequestThrottled() = write("epochRequestsThrottled=+1")

    /**
     * Why a wake for this peer could not even be addressed.
     *
     * `not_registered` covered a peer without a pinned key, an unprepared local
     * exchange secret and an unreadable store at once - three different fixes.
     */
    fun noteWakeDetail(tag: String) = write("lastWakeDetail=${tag.take(24)}")

    /**
     * Read the stored record plus the facts that can be read live. Never throws:
     * a report built while the push files are unreadable must still render.
     */
    fun snapshot(
        context: Context,
        gateOpen: Boolean,
        receiveEnabled: Boolean,
        endpointConfigured: Boolean,
    ): PushSnapshot {
        val app = context.applicationContext
        val stored = try {
            app.getSharedPreferences(FILE, Context.MODE_PRIVATE).all
        } catch (_: Exception) {
            // Unreadable store: the report shows defaults instead of failing.
            Log.w(TAG, "push counters unreadable")
            emptyMap<String, Any?>()
        }
        fun text(key: String): String? = stored[key] as? String
        fun number(key: String): Long = (stored[key] as? Long) ?: 0L
        return PushSnapshot(
            recentStages = PushStageTimeline.snapshot(),
            gateOpen = gateOpen,
            receiveEnabled = receiveEnabled,
            tokenRecorded = tokenPresent(app),
            endpointConfigured = endpointConfigured,
            registeredRoutes = routeCount(app),
            registrationReason = runCatching {
                PushRegisterReason.valueOf(text("regReason") ?: PushRegisterReason.NONE.name)
            }.getOrDefault(PushRegisterReason.NONE),
            storageReason = text("storageReason"),
            phase = runCatching { PushPhase.valueOf(text("phase") ?: "UNKNOWN") }.getOrDefault(PushPhase.UNKNOWN),
            lastRegisterAtMs = number("lastRegisterAt"),
            signalsReceived = number("signals"),
            signalsRejected = number("signalsRejected"),
            lastSignalAtMs = number("lastSignalAt"),
            wakeAttempts = number("wakeAttempts"),
            wakeNetworkAttempts = number("wakeNetwork"),
            lastWake = runCatching { PushWakeOutcome.valueOf(text("lastWake") ?: "NONE") }
                .getOrDefault(PushWakeOutcome.NONE),
            lastWakeAtMs = number("lastWakeAt"),
            lastWakeAcceptedAtMs = number("lastWakeAcceptedAt"),
            endpointCheckedAtMs = number("endpointAt"),
            peerEpochs = epochCount(app),
            inProcessWakeAtMs = number("inProcessWakeAt"),
            workerWakeAtMs = number("workerWakeAt"),
            recoveryTriggers = number("recovery"),
            lastRecovery = text("lastRecovery") ?: "-",
            lastRecoveryAtMs = number("lastRecoveryAt"),
            inboxPending = inboxSummary(app),
            endpointReachable = when (text("endpoint")) {
                "ok" -> true
                "no" -> false
                else -> null
            },
            lastError = text("lastError") ?: "-",
            tokenError = text("tokenError"),
            epochOfferMessage = number("epochOfferMessage"),
            epochOfferMailbox = number("epochOfferMailbox"),
            epochOfferBlocked = number("epochOfferBlocked"),
            epochOfferBlockReason = text("lastEpochOffer") ?: "-",
            epochImportApplied = number("epochImportApplied"),
            epochImportRejected = number("epochImportRejected"),
            epochImportReason = text("lastEpochImport") ?: "-",
            epochImportDuplicate = number("epochImportDuplicate"),
            epochOfferNoChat = number("epochOfferNoChat"),
            epochRequests = number("epochRequests"),
            epochRequestsThrottled = number("epochRequestsThrottled"),
            lastEpochRequestAtMs = number("epochRequestAt"),
            lastWakeDetail = text("lastWakeDetail") ?: "-",
            groupWakeAttempts = number("groupWakeAttempts"),
            groupWakeAccepted = number("groupWakeAccepted"),
        )
    }

    /** True when a token fingerprint was stored; false also on any read failure. */
    private fun tokenPresent(app: Context): Boolean = try {
        PushServiceLocator.sharedOrNull(app)?.journals?.tokens?.present() ?: false
    } catch (_: Exception) {
        // A missing journal is reported as "no token", never as a crash.
        Log.w(TAG, "token journal unreadable")
        false
    }

    /**
     * Number of epochs announced by correspondents, or null when unreadable.
     *
     * The other half of the address: a registered route of ours lets the peer
     * wake us, and the peer's epoch is the only thing that lets us wake them.
     */
    private fun epochCount(app: Context): Int? = try {
        PushServiceLocator.sharedOrNull(app)?.journals?.epochs?.indexedEpochs()
    } catch (_: Exception) {
        Log.w(TAG, "push epoch store unreadable")
        null
    }

    /**
     * Состояние ящика пробуждения, прочитанное здесь и сейчас.
     *
     * Раньше отчёт брал сохранённую строку `inbox`, но её никто не писал:
     * `noteInbox` не вызывается ни из одного места, поэтому в отчёте всегда
     * стояло «?» — и это читалось как поломка ящика. В отчётах CUBOT
     * KINGKONG X/9 (2026-12-05) так было в обоих. Теперь число берётся из
     * самой очереди: пусто, сколько ждёт и когда ближайшее.
     */
    private fun inboxSummary(app: Context): String = try {
        val inbox = PushServiceLocator.sharedOrNull(app)?.journals?.inbox
            ?: return "не используется"
        val now = System.currentTimeMillis()
        when (val pending = inbox.pending(now)) {
            PushWakeInbox.PendingResult.Empty -> "пусто"
            PushWakeInbox.PendingResult.Unavailable -> "не читается"
            is PushWakeInbox.PendingResult.Pending -> {
                val waitMs = (pending.readyAtMs - now).coerceAtLeast(0)
                "ждёт, ближайшее через " + when {
                    waitMs < 60_000 -> "меньше минуты"
                    waitMs < 3_600_000 -> "${waitMs / 60_000} мин"
                    else -> "${waitMs / 3_600_000} ч"
                }
            }
        }
    } catch (error: Exception) {
        // Never fail the whole report over a diagnostic read.
        Log.w(TAG, "wake inbox unreadable")
        "не читается"
    }

    /** Number of indexed routes, or null when the index cannot be read. */
    private fun routeCount(app: Context): Int? = try {
        PushServiceLocator.sharedOrNull(app)?.journals?.registrations?.indexedRoutes()
    } catch (_: Exception) {
        // Null means "cannot tell", which the report prints as such.
        Log.w(TAG, "route index unreadable")
        null
    }

    /** Accumulating writes are a read-modify-write on purpose: volume is tiny. */
    private fun write(vararg updates: String) {
        try {
            val app = appContext ?: return
            val prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            for (update in updates) {
                val separator = update.indexOf('=')
                if (separator <= 0) continue
                val key = update.substring(0, separator)
                val raw = update.substring(separator + 1)
                if (raw.startsWith("+")) {
                    val delta = raw.drop(1).toLongOrNull() ?: continue
                    editor.putLong(key, (prefs.getLong(key, 0L) + delta).coerceAtLeast(0L))
                } else if (key in KEY_IS_NUMBER && raw.toLongOrNull() != null) {
                    editor.putLong(key, raw.toLong())
                } else {
                    editor.putString(key, raw.take(40))
                }
            }
            editor.apply()
        } catch (_: Exception) {
            // Diagnostics is never allowed to break a delivery attempt.
            Log.w(TAG, "push diagnostics unavailable")
        }
    }

    private val KEY_IS_NUMBER = setOf(
        "lastRegisterAt", "lastSignalAt", "lastWakeAt",
        "inProcessWakeAt", "workerWakeAt",
        "endpointAt", "lastWakeAcceptedAt", "epochRequestAt",
        // `lastRecoveryAt` писался как строка, поэтому отчёт всегда печатал
        // «последнее=запуск приложения (не было)» рядом с «восстановление
        // маршрута=46 раз» — время было, но не читалось (отчёт HONOR ALI-NX1,
        // 2026-12-18). Два других ключа никто не читает, но пусть лежат числом:
        // иначе первое же добавление строки в отчёт снова покажет «не было».
        "lastRecoveryAt", "epochOfferAt", "epochImportAt",
    )

    /**
     * Set once per process by [install]; the writers are called from deep inside
     * the runtime where a Context is not always at hand.
     */
    @Volatile
    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }
}
