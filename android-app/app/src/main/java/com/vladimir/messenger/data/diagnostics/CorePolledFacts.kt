package com.vladimir.messenger.data.diagnostics

/**
 * Факты ядра, снятые ОПРОСОМ в момент построения отчёта, а не из хвоста
 * logcat (`docs/DIAG_2026-12-26_server7_630.md`, пп. A/B/D).
 *
 * Источник — хвост машинной строки `direct_channel_status`:
 * `relayq=свои,сигналы,чужие,всего,получатели,вытеснения,предел,старейшее-с`,
 * `dropf=`/`dropo=` — кумулятивные отбросы по лимитам с запуска очереди,
 * `clsp/clsw/clsa/clsg` — свои по классам (личное/пробуждение/тревога/
 * прочее), `pwr=` — счётчики APU_POWER в порядке `summary_line`.
 *
 * Старые сборки ядра токенов не печатают: парсер возвращает null, и вызов
 * честно остаётся на прежнем пути через logcat — без выдуманных нулей.
 * Живёт отдельным файлом: `DiagnosticsReport` и `TransferDiagnostics` у
 * потолков размера держаться не должны.
 */
data class RelayQueueCoreFacts(
    val own: Long,
    val ownTransients: Long,
    val foreign: Long,
    val total: Long,
    val recipients: Long,
    val ownEvictions: Long,
    val ownLimit: Long,
    /** Секунды; -1 — своей переписки нет (ядро печатает «нет»). */
    val ownOldestSecs: Long,
    val droppedFullForeign: Long,
    val droppedFullOwn: Long,
    /** Разбивка в формате журнала ядра («личное N, пробуждение M, …») или null. */
    val byClass: String?,
) {
    companion object {
        private val QUEUE = Regex("""\brelayq=(-?\d+(?:,-?\d+){7})\b""")
        private val DROP_F = Regex("""\bdropf=(\d+)""")
        private val DROP_O = Regex("""\bdropo=(\d+)""")
        private val CLS_P = Regex("""\bclsp=(\d+)""")
        private val CLS_W = Regex("""\bclsw=(\d+)""")
        private val CLS_A = Regex("""\bclsa=(\d+)""")
        private val CLS_G = Regex("""\bclsg=(\d+)""")

        fun parse(directStatus: String?): RelayQueueCoreFacts? {
            if (directStatus.isNullOrEmpty()) return null
            val nums = QUEUE.find(directStatus)?.groupValues?.get(1)
                ?.split(',')?.mapNotNull { it.toLongOrNull() } ?: return null
            if (nums.size != 8) return null
            fun num(regex: Regex): Long =
                regex.find(directStatus)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val byClass = listOf(
                "личное" to num(CLS_P),
                "пробуждение" to num(CLS_W),
                "тревога" to num(CLS_A),
                "прочее" to num(CLS_G),
            ).filter { it.second > 0L }
                .joinToString(", ") { "${it.first} ${it.second}" }
                .ifEmpty { null }
            return RelayQueueCoreFacts(
                own = nums[0],
                ownTransients = nums[1],
                foreign = nums[2],
                total = nums[3],
                recipients = nums[4],
                ownEvictions = nums[5],
                ownLimit = nums[6],
                ownOldestSecs = nums[7],
                droppedFullForeign = num(DROP_F),
                droppedFullOwn = num(DROP_O),
                byClass = byClass,
            )
        }
    }
}

/** Разбор `pwr=` (все счётчики `APU_POWER` по порядку) в тот же снимок, что и logcat-строка. */
fun parsePolledPower(directStatus: String?): PowerActivitySnapshot? {
    if (directStatus.isNullOrEmpty()) return null
    val nums = Regex("""\bpwr=(\d+(?:,\d+){17})\b""").find(directStatus)
        ?.groupValues?.get(1)?.split(',')?.mapNotNull { it.toLongOrNull() } ?: return null
    if (nums.size != 18) return null
    return PowerActivitySnapshot(
        nativePresent = true,
        nativeWindows = nums[0],
        stunProbes = nums[1],
        mdnsScans = nums[2],
        mdnsPublishes = nums[3],
        pexRounds = nums[4],
        directPresenceRounds = nums[5],
        mqttPresencePublishes = nums[6],
        mqttGossipPublishes = nums[7],
        mqttRelayPublishes = nums[8],
        mqttInboundEvents = nums[9],
        mqttInboundRelay = nums[10],
        mqttInboundPublic = nums[11],
        mqttInboundDuplicates = nums[12],
        quicConnectsOut = nums[13],
        quicAcceptsIn = nums[14],
        quicFramesOut = nums[15],
        quicFramesIn = nums[16],
        quicIdleClosed = nums[17],
    )
}

/**
 * Опрос ядра свежее и полнее хвоста logcat: факты из [facts] перекрывают
 * разобранные из журнала поля очереди и помечаются как опросные
 * (`relayQueuePolled`) и кумулятивные, где это правда.
 */
internal fun DiagnosticsFacts.withRelayQueueCoreFacts(facts: RelayQueueCoreFacts?): DiagnosticsFacts {
    if (facts == null) return this
    return copy(
        relayQueueOwn = facts.own,
        relayQueueForeign = facts.foreign,
        relayQueueOwnSignals = facts.ownTransients,
        relayQueueRecipients = facts.recipients,
        relayQueueOwnLimit = facts.ownLimit,
        relayQueueOwnOldestSecs = facts.ownOldestSecs.takeIf { it >= 0L },
        relayQueueByClass = facts.byClass ?: relayQueueByClass,
        relayQueueOwnEvictions = facts.ownEvictions,
        relayQueueOwnEvictionsAreCumulative = true,
        relayQueueFull = facts.droppedFullForeign,
        relayQueueFullCumulative = true,
        relayQueueDroppedOwnFull = facts.droppedFullOwn,
        relayQueuePolled = true,
    )
}
