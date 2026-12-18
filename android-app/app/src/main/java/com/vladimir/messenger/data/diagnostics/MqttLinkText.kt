package com.vladimir.messenger.data.diagnostics

// =============================================================================
// MQTTLINKTEXT.KT — «Сообщения сети» по-человечески, одним разбором на всё
// =============================================================================
// Ядро отдаёт одну строку: «MQTT: <режим>, ConnAck N с назад[, ошибка N с
// назад: текст]». Её показывают и карточка «Сообщения сети» в настройках, и
// отчёт «Логи». Раньше разбор жил внутри SettingsViewModel; теперь он здесь,
// чтобы оба места говорили ОДНО И ТО ЖЕ и чтобы формат проверялся
// JVM-тестами на runner (файл не тянет Android, см. DiagnosticsReport.kt).
//
// Логика статуса: что произошло ПОЗЖЕ — то и состояние. ConnAck приходит раз
// на (пере)подключение, поэтому «подтверждена N назад» = сколько живёт
// текущая сессия связи с брокером.
// =============================================================================

/** Человекочитаемый разбор строки MQTT ядра. */
object MqttLinkText {

    /** Разобранная строка. null — это не строка MQTT (пусто/другой формат). */
    data class State(
        /** «через relay по TLS-443», «через брокер по TCP», «через SOCKS5»… Адрес сервера не показываем. */
        val path: String,
        val connAckAgoSec: Int?,
        val errorAgoSec: Int?,
        val errorText: String,
        /** Резервный путь из хвоста строки ядра: «wss/ready», «public_tcp/starting»… */
        val secondary: String? = null,
        /**
         * Причина, по которой резерв не жив: «network», «bridge_unavailable»,
         * «channel_closed», «duplicate», «stopped». null, если резерв жив или
         * сборка ещё не присылает причину.
         */
        val secondaryReason: String? = null,
        /** Основной канал — наш relay (WSS). */
        val primaryIsRelay: Boolean = false,
    ) {
        /** Связь подтверждена, и после неё ошибок не было. */
        val connected: Boolean
            get() = connAckAgoSec != null && (errorAgoSec == null || connAckAgoSec <= errorAgoSec)

        /** Связь была, но позже сорвалась: сейчас переподключаемся сами. */
        val droppedAfterConnect: Boolean
            get() = connAckAgoSec != null && errorAgoSec != null && errorAgoSec < connAckAgoSec

        /**
         * Держит ли телефон наш relay — общий брокер роя.
         *
         * Публичные брокеры независимы и топики между ними не пересылаются,
         * поэтому общий путь с роем есть, только когда телефон реально держит
         * relay: основным каналом или готовым резервом. `same_as_primary` —
         * это дубль основного (основной уже relay), он тоже общий.
         */
        val hasCommonRelay: Boolean
            get() = primaryIsRelay || secondary == "wss/ready" || secondary == "wss/same_as_primary"
    }

    private val connAckRegex = Regex("ConnAck (\\d+) с назад")
    private val errorRegex = Regex(", ошибка (\\d+) с назад: (.+)$")
    // Хвост резерва — « · mqtt_secondary=wss/backoff reason=network». Причина
    // необязательна: старые сборки и живой резерв её не присылают.
    private val secondaryRegex =
        Regex("\\s*·\\s*mqtt_secondary=([a-z_]+/[a-z_]+)(?:\\s+reason=([a-z_]+))?")

    /** Разбор; null — если строка не начинается с «MQTT: » или режим пуст. */
    fun parse(raw: String): State? {
        if (!raw.startsWith("MQTT: ")) return null
        val body = raw.removePrefix("MQTT: ")
        val path = pathOf(body) ?: return null
        val connAckSec = connAckRegex.find(body)?.groupValues?.get(1)?.toIntOrNull()
        val errMatch = errorRegex.find(body)
        val errSec = errMatch?.groupValues?.get(1)?.toIntOrNull()
        // Хвост « · mqtt_secondary=…» — это резерв, а не текст ошибки: раньше
        // он прилипал к ошибке и в отчёте читался как её часть.
        val errText = errMatch?.groupValues?.get(2)
            ?.replace(secondaryRegex, "")
            ?.trim()
            .orEmpty()
        val secondaryMatch = secondaryRegex.find(body)
        val secondary = secondaryMatch?.groupValues?.get(1)
        val secondaryReason = secondaryMatch?.groupValues?.get(2)?.takeIf { it.isNotBlank() }
        // Основной канал — relay, если режим называет наш relay-домен. Путь
        // уже обезличен ("через наш сервер"), поэтому смотрим сырой режим.
        val mode = body.substringBefore(", ConnAck").trim()
        val primaryIsRelay = mode.startsWith("wss") || mode.contains("relay") ||
            mode.contains("наш брокер")
        return State(
            path = path,
            connAckAgoSec = connAckSec,
            errorAgoSec = errSec,
            errorText = errText,
            secondary = secondary,
            secondaryReason = secondaryReason,
            primaryIsRelay = primaryIsRelay,
        )
    }

    /** Человекочитаемая строка целиком; пусто = экран покажет сырую строку ядра. */
    fun humanize(raw: String): String {
        val state = parse(raw) ?: return ""
        val head = when {
            state.connected ->
                "🟢 На связи (подтверждена ${humanAgo(state.connAckAgoSec ?: 0)})"
            state.connAckAgoSec != null ->
                "🟡 Был перебой ${humanAgo(state.errorAgoSec ?: 0)} — подключаемся снова сами"
            state.errorAgoSec != null ->
                "🟡 Нет ответа, соединение восстанавливается автоматически " +
                    "(${humanError(state.errorText)})"
            else -> "🟡 Подключаемся…"
        }
        return "$head · ${state.path}"
    }

    /**
     * Строка про общий брокер — сразу видно, может ли телефон общаться с роем.
     *
     * Общий брокер — наш relay. Публичные брокеры независимы, и если резерв не
     * держит relay, телефон физически не обменяется кадрами с теми, кто сидит
     * только на relay (отчёты 2026-11-25 и 2026-12-18). null — строка не
     * разобрана.
     */
    fun commonBrokerLine(raw: String): String? {
        val state = parse(raw) ?: return null
        val reserve = state.secondary ?: "неизвестно"
        return if (state.hasCommonRelay) {
            "общий брокер: есть · основной ${state.path}, резерв $reserve"
        } else {
            "общий брокер: НЕТ · основной ${state.path}, резерв $reserve"
        }
    }

    /**
     * Путь связи. Адрес сервера не показываем (просьба владельца, 2026-09-19):
     * в интерфейсе только нейтральные слова.
     */
    fun pathOf(body: String): String? {
        val mode = body.substringBefore(", ConnAck").trim()
        return when {
            mode.isEmpty() -> null
            // The launcher/VM-safe route is an outbound WebSocket over TLS 443.
            // Say that explicitly: «обходной канал» did not tell a person
            // whether the app was using the permitted HTTPS path or a local
            // proxy.
            mode.startsWith("wss") || mode.contains("relay") ->
                "через relay по TLS-443"
            mode.contains("наш брокер") &&
                (mode.contains("переход") || mode.contains("не ответили")) ->
                "через наш сервер (прямой путь не прошёл)"
            mode.contains("наш брокер") -> "через наш сервер"
            mode.contains("SOCKS5") -> "через SOCKS5-мост"
            mode.startsWith("tcp") -> "через брокер по TCP"
            else -> mode
        }
    }

    /**
     * Ошибка пришла от РЕЗЕРВНОГО канала («вторичный: …»), а не от основного.
     *
     * Различать обязательно: основной канал в это время может быть полностью
     * рабочим, и «связь сломана» здесь — неверный вывод. В отчётах с пяти
     * телефонов `v11.74.558` (2026-11-21) ровно эта строка стояла рядом с
     * «на связи».
     */
    fun isSecondaryError(rawError: String): Boolean =
        rawError.trimStart().startsWith("вторичный", ignoreCase = true)

    /**
     * Причина состояния резерва — по-человечески.
     *
     * Без неё `mqtt_secondary=wss/starting` в отчёте не говорил, почему резерв не
     * поднялся (отчёты `server67`/`server1`, 2026-12-18). Код приходит из ядра
     * и адреса не содержит.
     */
    fun humanSecondaryReason(reason: String?): String = when (reason) {
        "network" -> "сеть не ответила или обрыв"
        "bridge_unavailable" -> "мост отказал (HTTP 4xx/5xx на рукопожатии)"
        "channel_closed" -> "канал уведомлений ядра закрыт"
        "duplicate" -> "дубль основного канала"
        "stopped" -> "остановлен"
        null -> "нет данных"
        else -> reason
    }

    /** «45 с назад» / «6 мин назад» / «3 ч назад» / «2 дн назад». */
    fun humanAgo(sec: Int): String = when {
        sec < 60 -> "$sec с назад"
        sec < 3600 -> "${sec / 60} мин назад"
        sec < 86_400 -> "${sec / 3600} ч назад"
        else -> "${sec / 86_400} дн назад"
    }

    /**
     * Строка `last_error=…` без дубля.
     *
     * Сырой текст добавляем только когда он отличается от перевода: при
     * совпадении отчёт HONOR ALI-NX1 (2026-12-18) печатал
     * `last_error=Mqtt state: Last pingreq isn't acked (Mqtt state: Last pingreq
     * isn't acked)` — фраза читалась как две разные ошибки подряд.
     */
    fun errorLine(rawError: String): String {
        val human = humanError(rawError)
        val raw = rawError.take(120)
        return if (raw == human) "last_error=$human" else "last_error=$human ($raw)"
    }

    /** Частые сетевые ошибки — по-человечески; незнакомое остаётся как есть. */
    fun humanError(rawError: String): String {
        val e = rawError.lowercase()
        return when {
            e.contains("refused") -> "узел не принял связь"
            e.contains("timed out") || e.contains("timeout") -> "не дождались ответа"
            e.contains("unreachable") -> "сеть до узла не доходит"
            e.contains("reset by peer") || e.contains("connection closed") -> "связь оборвалась"
            e.contains("dns") || e.contains("name or service not known") ||
                e.contains("lookup") -> "не удалось найти адрес узла"
            rawError.isBlank() -> "сеть не ответила"
            else -> rawError
        }
    }
}
