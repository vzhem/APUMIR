package com.vladimir.messenger.data.diagnostics

import com.vladimir.messenger.service.OutgoingPiggybackPolicy

/**
 * Раздел `[расход энергии по узлам]` для окна «Логи» — без зависимостей от
 * `android.*`, чтобы форматирование и разбор сводки ядра проверялись чистыми
 * JVM-тестами.
 *
 * Показывает на человеческом языке и в машинных полях, **на что именно**
 * тратятся CPU, радиомодуль (QUIC / MQTT / STUN / mDNS / PEX) и попутное
 * 15-секундное окно после отправки сообщения.
 */
data class PowerActivitySnapshot(
    val nativePresent: Boolean = false,
    val nativeWindowActive: Boolean = false,
    val nativeWindows: Long = 0,
    val stunProbes: Long = 0,
    val mdnsScans: Long = 0,
    val mdnsPublishes: Long = 0,
    val pexRounds: Long = 0,
    val directPresenceRounds: Long = 0,
    val mqttPresencePublishes: Long = 0,
    val mqttGossipPublishes: Long = 0,
    val mqttRelayPublishes: Long = 0,
    val mqttInboundEvents: Long = 0,
    /** Входящие кадры с нашего моста (WSS через Cloudflare). */
    val mqttInboundRelay: Long = 0,
    /** Входящие кадры с публичного брокера (сторонний, не тратит лимит Cloudflare). */
    val mqttInboundPublic: Long = 0,
    /** Входящие кадры, отброшенные как точный дубль второго брокера. */
    val mqttInboundDuplicates: Long = 0,
    val quicConnectsOut: Long = 0,
    val quicAcceptsIn: Long = 0,
    val quicFramesOut: Long = 0,
    val quicFramesIn: Long = 0,
    val quicIdleClosed: Long = 0,
) {
    fun render(
        piggyback: OutgoingPiggybackPolicy.Stats,
        operations: List<OperationHealth>,
        /**
         * Разбивка `события_ядра` по типам событий (см. [OperationDetailHealth]).
         *
         * Отчёт CUBOT KINGKONG 9 (2026-11-23): 26 927 кругов на 3 052 285 мс —
         * треть окна, а виновника по числу не видно. Тип события называет его
         * прямо, поэтому следующая правка выбирается по метрике.
         */
        coreEventDetails: List<OperationDetailHealth> = emptyList(),
        /**
         * Разбивка фоновых задач WorkManager по именам (см. [WorkLoadLabels]).
         *
         * Нужна, потому что `WM.task-1..4` в отчёте `apu-diag/6` — пул потоков,
         * а не задача: 85 минут CPU нельзя было никому приписать.
         */
        workerDetails: List<OperationDetailHealth> = emptyList(),
        chargeCounterUah: Long? = null,
        currentNowUa: Long? = null,
        rxBytesUid: Long? = null,
        txBytesUid: Long? = null,
        /**
         * Самоконтроль нагрузки ([com.vladimir.messenger.data.swarm.LoadGovernor]):
         * режим «Я сервер», бюджет, нагрузка последнего окна и текущее решение.
         *
         * Владелец 2026-11-24: серверный телефон должен «выполнять весь процесс,
         * но тоже себя контролировать». По этой строке видно, что контроль
         * работает, а не обещан.
         */
        loadGovernor: LoadGovernorLine? = null,
    ): String = buildString {
        appendLine("[расход энергии по узлам]")
        loadGovernor?.let { governor ->
            appendLine(
                "самоконтроль нагрузки: сервер=${governor.serverMode} · бюджет=${governor.budgetPercent}% · " +
                    "окно=${governor.loadPercent}% · состояние=" +
                    (if (governor.throttled) "уступаем чужие копии" else "работаем полностью") +
                    " (${governor.reason}) · уступал раз=${governor.yields}",
            )
        }
        if (chargeCounterUah != null || currentNowUa != null || rxBytesUid != null || txBytesUid != null) {
            appendLine(
                "battery_charge_uah=${chargeCounterUah ?: -1} · battery_current_now_ua=${currentNowUa ?: -1} · " +
                    "app_uid_rx_bytes=${rxBytesUid ?: -1} · app_uid_tx_bytes=${txBytesUid ?: -1}",
            )
            appendLine("Трафик UID — накопленный с загрузки телефона, не скорость. Заряд и ток — снимок; знак тока зависит от прошивки.")
        }
        appendLine(
            "piggyback_window_15s: active=${piggyback.active} · remaining_ms=${piggyback.remainingMs} · " +
                "opened=${piggyback.windowsOpened} · flushes=${piggyback.flushesScheduled} · " +
                "last_flush_ago_ms=${piggyback.lastFlushAgoMs} · dirty=${piggyback.dirty}",
        )
        if (nativePresent) {
            appendLine(
                "радио ядра (с запуска движка): " +
                    "окна_отправки=$nativeWindows · STUN=$stunProbes · mDNS_поиск=$mdnsScans · mDNS_анонс=$mdnsPublishes · " +
                    "PEX=$pexRounds · прямой_пульс=$directPresenceRounds",
            )
            appendLine(
                "брокер и QUIC (с запуска движка): " +
                    "MQTT_маяк=$mqttPresencePublishes · MQTT_слухи=$mqttGossipPublishes · MQTT_пересылка_исх=$mqttRelayPublishes · " +
                    "MQTT_входящие=$mqttInboundEvents · QUIC_исх_соед=$quicConnectsOut · QUIC_вх_соед=$quicAcceptsIn · " +
                    "QUIC_исх_кадров=$quicFramesOut · QUIC_вх_кадров=$quicFramesIn · QUIC_закрыто_по_простою=$quicIdleClosed",
            )
            // Разбивка входящих кадров по брокерам. Владелец 2026-12-25:
            // «сначала чтобы у нас были отчёты и данные чтобы было видно где
            // поправлять». Пока этих чисел не было, нельзя было отличить
            // «публичный брокер возит половину трафика» от «он молтит».
            appendLine(
                "входящие кадры по брокерам (с запуска движка): с нашего моста=$mqttInboundRelay · " +
                    "с публичного брокера=$mqttInboundPublic · дублей отброшено=$mqttInboundDuplicates",
            )
            appendLine(
                "Наш мост идёт через Cloudflare и тратит дневной лимит запросов; публичный брокер сторонний и лимит не тратит, " +
                    "но тратит трафик и батарею. Пока «с публичного брокера» больше нуля, часть собеседников доступна только через него, " +
                    "и отказываться от него нельзя.",
            )
        } else {
            appendLine("радио ядра: сводка APU_POWER ещё не попала в выборку logcat (движок только запущен или в режиме зеркала).")
        }
        val topOps = operations
            .filter { it.completed > 0 || it.inFlight > 0 }
            .sortedByDescending { it.totalMs }
            .take(6)
        if (topOps.isNotEmpty()) {
            val summary = topOps.joinToString(", ") { op ->
                "${humanOpName(op.operation)}=${op.totalMs}мс (${op.completed} раз, макс ${op.maxMs}мс)"
            }
            appendLine("топ фоновых задач (сумма за всё время процесса, стеновое время с IO): $summary")
            // Отчёт `сервер7` (2026-11-22) дал `файлы` 69 889 411 мс, и это
            // читалось как «одна передача шла 19 часов». Это СУММА всех кругов
            // насоса с запуска службы: в неё входят и ожидание прямого канала,
            // и паузы между кругами. Одна строка ниже снимает догадку, но не
            // прячет число: самый долгий ОДИН круг виден рядом.
            appendLine(
                "Сумма — не задержка: это все круги вместе с запуска службы. " +
                    "Задачи могут идти параллельно; эти суммы нельзя складывать как время CPU или расход батареи.",
            )
            if (coreEventDetails.isNotEmpty()) {
                appendLine(
                    "события_ядра по типам (сумма за всё время процесса): " +
                        coreEventDetails.joinToString(", ") { detail ->
                            "${detail.detail}=${detail.totalMs}мс (${detail.completed} раз, макс ${detail.maxMs}мс)"
                        },
                )
            }
            val paused = operations.filter { it.paused > 0 }.sortedByDescending { it.pausedMaxMs }.take(3)
            if (paused.isNotEmpty()) {
                appendLine(
                    "самые длинные паузы процесса (не время работы и не доказательство завершения процесса): " + paused.joinToString(", ") { op ->
                        "${humanOpName(op.operation)}=${op.paused} раз, макс ${op.pausedMaxMs}мс"
                    },
                )
            }
        }
        // Своя строка вне блока «топ фоновых задач»: задача WorkManager может
        // работать, пока остальные измерения молчат.
        WorkLoadLabels.reportLine(workerDetails)?.let { line ->
            appendLine("фоновые задачи по именам (сумма за всё время процесса): $line")
        }
        appendLine("В тихом покое растут только MQTT_маяк (~1/мин в малой сети) и входящие кадры; STUN/PEX/прямой_пульс/слухи должны расти только при смене сети или в 15-секундном окне отправки.")
    }

    /**
     * Строка самоконтроля: всё уже посчитано [com.vladimir.messenger.data.swarm.ForeignTransitGovernor].
     * Отдельный тип, чтобы форматирование проверялось JVM-тестом без Android.
     */
    data class LoadGovernorLine(
        val serverMode: Boolean,
        val budgetPercent: Int,
        val loadPercent: Int,
        val throttled: Boolean,
        val reason: String,
        val yields: Long,
    )

    companion object {
        private const val MARKER = "APU_POWER:"
        private val fieldRegex = Regex("""([a-z_]+)=([A-Za-z0-9]+)""")

        fun parseLatest(lines: List<String>): PowerActivitySnapshot {
            for (line in lines.asReversed()) {
                val idx = line.indexOf(MARKER)
                if (idx < 0) continue
                val map = HashMap<String, String>()
                for (match in fieldRegex.findAll(line.substring(idx + MARKER.length))) {
                    map[match.groupValues[1]] = match.groupValues[2]
                }
                if (map.isEmpty()) continue
                fun num(key: String): Long = map[key]?.toLongOrNull() ?: 0L
                return PowerActivitySnapshot(
                    nativePresent = true,
                    nativeWindowActive = map["window_active"] == "true",
                    nativeWindows = num("windows"),
                    stunProbes = num("stun"),
                    mdnsScans = num("mdns_scan"),
                    mdnsPublishes = num("mdns_pub"),
                    pexRounds = num("pex"),
                    directPresenceRounds = num("ppres"),
                    mqttPresencePublishes = num("mqtt_pres"),
                    mqttGossipPublishes = num("mqtt_gossip"),
                    mqttRelayPublishes = num("mqtt_relay_out"),
                    mqttInboundEvents = num("mqtt_in"),
                    mqttInboundRelay = num("mqtt_in_relay"),
                    mqttInboundPublic = num("mqtt_in_public"),
                    mqttInboundDuplicates = num("mqtt_in_dup"),
                    quicConnectsOut = num("quic_conn_out"),
                    quicAcceptsIn = num("quic_conn_in"),
                    quicFramesOut = num("quic_out"),
                    quicFramesIn = num("quic_in"),
                    quicIdleClosed = num("quic_idle_closed"),
                )
            }
            return PowerActivitySnapshot()
        }

        private fun humanOpName(op: DiagnosticOperation): String = when (op) {
            DiagnosticOperation.CORE_EVENTS -> "события_ядра"
            DiagnosticOperation.FILE_PUMP -> "файлы"
            DiagnosticOperation.GROUP_FILE_PUMP -> "файлы_групп"
            DiagnosticOperation.APK_PUMP -> "раздача_APK"
            DiagnosticOperation.DIRECT_DELETE_PUMP -> "удаления_личн"
            DiagnosticOperation.GROUP_DELETE_PUMP -> "удаления_групп"
            DiagnosticOperation.CHAT_RETRY_PUMP -> "повтор_чата"
            DiagnosticOperation.STORY_PUMP -> "истории"
            DiagnosticOperation.REPORT_FACTS -> "сбор_отчёта"
            DiagnosticOperation.LOGCAT_READ -> "чтение_logcat"
            DiagnosticOperation.STORAGE_AUDIT -> "аудит_SQLite"
            DiagnosticOperation.KEY_MODE_PROBE -> "проверка_ключей"
            DiagnosticOperation.FEATURE_PACK_PUMP -> "пакеты_функций"
            DiagnosticOperation.OUTBOX_PUMP -> "очередь_исходящих"
            DiagnosticOperation.UNCONFIRMED_OUTBOX_PUMP -> "ждущие_ACK"
            DiagnosticOperation.CUSTODY_RECONCILE -> "сверка_кастодии"
            DiagnosticOperation.DEFERRED_DELIVERY_PUMP -> "отложенные_письма"
            DiagnosticOperation.PIGGYBACK_FLUSH -> "попутное_окно_15с"
            DiagnosticOperation.PIGGYBACK_TASK -> "попутная_задача"
            DiagnosticOperation.FILE_PUMP_WAIT -> "ожидание_очереди_файлов"
            DiagnosticOperation.HELLO_SWEEP -> "обмен_ключами_файлов"
            // Своё имя у каждой задачи: общий счётчик называет пул, а не задачу.
            DiagnosticOperation.WORKER -> "фоновые_задачи"
        }
    }
}
