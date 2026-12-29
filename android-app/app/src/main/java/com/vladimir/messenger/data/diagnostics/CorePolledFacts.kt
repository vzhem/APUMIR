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
    /** Отказы своих по классам (токены dropp/dropw); null — ядро их не печатает. */
    val droppedPersonal: Long?,
    val droppedWake: Long?,
    /** Получатели у предела (токен rlim=свои,чужие); null — токена нет. */
    val ownAtLimit: Long?,
    val foreignAtLimit: Long?,
    /** Разбивка в формате журнала ядра («личное N, пробуждение M, …») или null. */
    val byClass: String?,
) {
    companion object {
        private val QUEUE = Regex("""\brelayq=(-?\d+(?:,-?\d+){7})\b""")
        private val DROP_F = Regex("""\bdropf=(\d+)""")
        private val DROP_O = Regex("""\bdropo=(\d+)""")
        private val DROP_P = Regex("""\bdropp=(\d+)""")
        private val DROP_W = Regex("""\bdropw=(\d+)""")
        private val RLIM = Regex("""\brlim=(\d+),(\d+)""")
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
            fun optNum(regex: Regex): Long? =
                regex.find(directStatus)?.groupValues?.get(1)?.toLongOrNull()
            val rlim = RLIM.find(directStatus)
            val ownAtLimit = rlim?.groupValues?.get(1)?.toLongOrNull()
            val foreignAtLimit = rlim?.groupValues?.get(2)?.toLongOrNull()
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
                droppedPersonal = optNum(DROP_P),
                droppedWake = optNum(DROP_W),
                ownAtLimit = ownAtLimit,
                foreignAtLimit = foreignAtLimit,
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
        relayQueueDroppedPersonal = facts.droppedPersonal,
        relayQueueDroppedWake = facts.droppedWake,
        relayQueueOwnAtLimit = facts.ownAtLimit,
        relayQueueForeignAtLimit = facts.foreignAtLimit,
        relayQueuePolled = true,
    )
}

/**
 * Расширенные опросные факты ядра (диаг 2026-12-26, п. F): причины отказов
 * прямого пути, исходы PEX с размерами каталога, транзит помощника,
 * перезапуски MQTT по причинам, версии presence, смены публичного адреса
 * и свежесть STUN. Все счётчики кумулятивны с запуска движка.
 *
 * Токены печатает только новое ядро; parse возвращает null целиком, если
 * хоть одна группа не сошлась, — никаких выдуманных нулей.
 */
data class CoreExtendedFacts(
    val quicFailQueue: Long,
    val quicFailConnect: Long,
    val quicFailNoRoute: Long,
    val quicFailStreamTimeout: Long,
    val quicFailStream: Long,
    val pexDelivered: Long,
    val pexVerified: Long,
    val pexFailed: Long,
    val pexRecords: Long,
    val pexIdentities: Long,
    val pexPending: Long,
    val transitAccepted: Long,
    val transitDeclined: Long,
    val transitLiveRoutes: Long,
    val mqttRestartStalled: Long,
    val mqttRestartChannelClosed: Long,
    val mqttRestartTaskFinished: Long,
    val mqttRestartProbeStopped: Long,
    val mqttRestartPlanned: Long,
    val presenceCurrentVersion: Long,
    val presenceOldVersion: Long,
    val presenceRejectedVersion: Long,
    val publicAddrChanges: Long,
    /** Секунды с последнего успеха STUN; -1 — успеха ещё не было. */
    val stunAgeSecs: Long,
    val stunDueSecs: Long,
    /** Мс от старта цикла сессии до первой готовой сессии; -1 — ещё не была готова. */
    val mqttFirstReadyMs: Long,
    /** Всего ConnAck обоих брокеров с запуска движка (флап без рестартов виден здесь). */
    val mqttConnacks: Long,
    /** Остаток swarm-окна в секундах на момент снимка (0 — окно закрыто). */
    val swarmWindowRemainingSecs: Long,
    /** Раундов PEX с подавленными публичными пробами при мёртвом UDP. */
    val pexSuppressedRounds: Long,
    /** Записей relay-очереди восстановлено при старте и время восстановления, мс. */
    val queueRestoreCount: Long,
    val queueRestoreMs: Long,
    /** Часть времени восстановления: purge протухших записей при старте, мс. */
    val queueRestorePurgeMs: Long,
    /** Сколько раз ConnAck не сбросил лестницу реконнекта (флап-демпфирование). */
    val mqttFlapDamps: Long,
    /**
     * Отказы STUN по причинам с запуска движка (2026-12-27, @server7: «STUN
     * не ответил ни разу» без причины в отчёте не чинилось). Значения по
     * умолчанию 0: строки старого ядра этих токенов не знают, и отсутствие
     * токенов НЕ должно обнулять весь снимок (parse ниже).
     */
    val stunFailResolve: Long = 0,
    val stunFailTimeout: Long = 0,
    val stunFailBadResponse: Long = 0,
    val stunFailSend: Long = 0,
    /** Часть quicFailConnect: именно таймауты CONNECT_TIMEOUT (цели молчали). */
    val quicFailConnectTimeout: Long = 0,
) {
    companion object {
        private fun nums(status: String, token: String, count: Int): List<Long>? {
            val found = Regex("""\b$token=(-?\d+(?:,-?\d+){${count - 1}})\b""")
                .find(status)?.groupValues?.get(1) ?: return null
            val values = found.split(',').mapNotNull { it.toLongOrNull() }
            return values.takeIf { it.size == count }
        }

        private fun one(status: String, token: String): Long? =
            Regex("""\b$token=(-?\d+)\b""").find(status)
                ?.groupValues?.get(1)?.toLongOrNull()

        fun parse(directStatus: String?): CoreExtendedFacts? {
            if (directStatus.isNullOrEmpty()) return null
            val qfail = nums(directStatus, "qfail", 5) ?: return null
            val pexd = nums(directStatus, "pexd", 3) ?: return null
            val pexs = nums(directStatus, "pexs", 3) ?: return null
            val tr = nums(directStatus, "tr", 3) ?: return null
            val mr = nums(directStatus, "mr", 5) ?: return null
            val pv = nums(directStatus, "pv", 3) ?: return null
            val pubchg = one(directStatus, "pubchg") ?: return null
            val stunAge = one(directStatus, "stunage") ?: return null
            val stunDue = one(directStatus, "stundue") ?: return null
            val sess = nums(directStatus, "sess", 8) ?: return null
            // Новые токены (2026-12-27) НЕОБЯЗАТЕЛЬНЫ: их отсутствие — старое
            // ядро в той же строке, а не повод терять весь снимок.
            val stunf = nums(directStatus, "stunf", 4) ?: listOf(0L, 0L, 0L, 0L)
            val qcto = one(directStatus, "qcto") ?: 0L
            return CoreExtendedFacts(
                quicFailQueue = qfail[0],
                quicFailConnect = qfail[1],
                quicFailNoRoute = qfail[2],
                quicFailStreamTimeout = qfail[3],
                quicFailStream = qfail[4],
                pexDelivered = pexd[0],
                pexVerified = pexd[1],
                pexFailed = pexd[2],
                pexRecords = pexs[0],
                pexIdentities = pexs[1],
                pexPending = pexs[2],
                transitAccepted = tr[0],
                transitDeclined = tr[1],
                transitLiveRoutes = tr[2],
                mqttRestartStalled = mr[0],
                mqttRestartChannelClosed = mr[1],
                mqttRestartTaskFinished = mr[2],
                mqttRestartProbeStopped = mr[3],
                mqttRestartPlanned = mr[4],
                presenceCurrentVersion = pv[0],
                presenceOldVersion = pv[1],
                presenceRejectedVersion = pv[2],
                publicAddrChanges = pubchg,
                stunAgeSecs = stunAge,
                stunDueSecs = stunDue,
                mqttFirstReadyMs = sess[0],
                mqttConnacks = sess[1],
                swarmWindowRemainingSecs = sess[2],
                pexSuppressedRounds = sess[3],
                queueRestoreCount = sess[4],
                queueRestoreMs = sess[5],
                queueRestorePurgeMs = sess[6],
                mqttFlapDamps = sess[7],
                stunFailResolve = stunf[0],
                stunFailTimeout = stunf[1],
                stunFailBadResponse = stunf[2],
                stunFailSend = stunf[3],
                quicFailConnectTimeout = qcto,
            )
        }
    }
}

/** Опросные расширенные факты перекрывают снимок целиком (или остаются null). */
internal fun DiagnosticsFacts.withCoreExtendedFacts(facts: CoreExtendedFacts?): DiagnosticsFacts =
    if (facts == null) this else copy(coreExtended = facts)

/**
 * Строки отчёта по расширенным фактам ядра (п. F). Живёт здесь, а не в
 * DiagnosticsReport: тот файл у потолка строк.
 */
internal fun StringBuilder.appendExtendedCoreFacts(facts: DiagnosticsFacts) {
    val ownAt = facts.relayQueueOwnAtLimit
    val foreignAt = facts.relayQueueForeignAtLimit
    if (ownAt != null && foreignAt != null) {
        appendLine("очередь ядра: получателей у предельного числа записей: своих=$ownAt чужих=$foreignAt (снимок ядра при снятии отчёта)")
    }
    val ext = facts.coreExtended ?: return
    appendLine(
        "прямой путь: отказы с запуска движка — очередь=${ext.quicFailQueue} подключение=${ext.quicFailConnect} " +
            "нет-маршрута=${ext.quicFailNoRoute} стрим-таймаут=${ext.quicFailStreamTimeout} стрим=${ext.quicFailStream}",
    )
    appendLine(
        "обнаружение соседей (PEX, с запуска): доставлено=${ext.pexDelivered} подтверждено подписью=${ext.pexVerified} " +
            "провалов=${ext.pexFailed}; каталог сейчас: записей=${ext.pexRecords} identity=${ext.pexIdentities} ожидает=${ext.pexPending}",
    )
    appendLine(
        "помощник-транзит (с запуска): маршрутов принято=${ext.transitAccepted} отклонено допуском=${ext.transitDeclined} " +
            "живых сейчас=${ext.transitLiveRoutes}",
    )
    appendLine(
        "MQTT перезапуски сессии по причинам (с запуска): завис=${ext.mqttRestartStalled} канал закрыт=${ext.mqttRestartChannelClosed} " +
            "задача завершена=${ext.mqttRestartTaskFinished} проба спроса=${ext.mqttRestartProbeStopped} плановые=${ext.mqttRestartPlanned}",
    )
    appendLine(
        "presence по версиям (события с запуска): текущая=${ext.presenceCurrentVersion} старая-в-допуске=${ext.presenceOldVersion} " +
            "отброшено как слишком старые=${ext.presenceRejectedVersion}",
    )
    val readyText = if (ext.mqttFirstReadyMs < 0L) {
        "первой готовности в этом запуске ещё не было"
    } else if (ext.mqttFirstReadyMs < 1000L) {
        // «через 0 с» из отчёта v11.74.632 прятало разницу между 50 и 950 мс.
        "первая готовность сессии через ${ext.mqttFirstReadyMs} мс после запуска движка"
    } else {
        "первая готовность сессии через ${ext.mqttFirstReadyMs / 1000} с после запуска движка"
    }
    val windowText = if (ext.swarmWindowRemainingSecs > 0L) {
        "осталось ${ext.swarmWindowRemainingSecs} с"
    } else {
        "закрыто (трафик через брокер разрешён)"
    }
    appendLine("MQTT старт: $readyText; ConnAck всего=${ext.mqttConnacks}; окно прямого поиска: $windowText; флап-демпфирование=${ext.mqttFlapDamps} раз")
    appendLine(
        "стартовая уборка: PEX по публичным адресам подавлено раундов=${ext.pexSuppressedRounds} " +
            "(признак мёртвого UDP); очередь восстановлена при старте: записей=${ext.queueRestoreCount} " +
            "за ${ext.queueRestoreMs} мс (purge ${ext.queueRestorePurgeMs} мс)",
    )
    val stunText = if (ext.stunAgeSecs < 0L) {
        "успешного STUN ещё не было"
    } else {
        "последний успех ${ext.stunAgeSecs} с назад, плановое обновление через ${ext.stunDueSecs} с"
    }
    appendLine("публичный адрес менялся с запуска (раз)=${ext.publicAddrChanges}; STUN: $stunText")
    val stunFails = ext.stunFailResolve + ext.stunFailTimeout + ext.stunFailBadResponse + ext.stunFailSend
    if (stunFails > 0L || ext.quicFailConnectTimeout > 0L) {
        appendLine(
            "STUN отказы по причинам (с запуска): нет DNS=${ext.stunFailResolve} " +
                "таймаут (UDP наружу не отвечает)=${ext.stunFailTimeout} битый ответ=${ext.stunFailBadResponse} " +
                "не отправилось=${ext.stunFailSend}; QUIC-подключений умерло таймаутом: ${ext.quicFailConnectTimeout}",
        )
    }
}
