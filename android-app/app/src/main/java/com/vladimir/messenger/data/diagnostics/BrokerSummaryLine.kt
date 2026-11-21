package com.vladimir.messenger.data.diagnostics

/**
 * Строка сводки «Брокер» — по разобранной строке ядра.
 *
 * Вынесено из `DiagnosticsReport.kt` по правилу god-файлов (AGENTS.md п. 8).
 *
 * Зачем отдельная ветка для резервного канала. В отчётах с пяти телефонов
 * `v11.74.558` (2026-11-21) стояло «на связи, подтверждена 8 с назад; 14 с
 * назад была ошибка: вторичный: Websocket: HTTP error: 500» — предупреждение
 * о второстепенном канале рядом с рабочим основным. Человек читает это как
 * «связь сломана». Теперь отказ резерва — сведения, а не тревога.
 */
internal fun brokerSummaryLine(facts: DiagnosticsFacts): DiagnosticsLine {
    val mqtt = MqttLinkText.parse(facts.mqttLine)
        ?: return DiagnosticsLine(DiagnosticsLevel.INFO, "Брокер", "ядро ещё не выбирало путь связи")
    val ackAgo = MqttLinkText.humanAgo(mqtt.connAckAgoSec ?: 0)
    val fresh = mqtt.errorAgoSec != null && mqtt.errorAgoSec <= FRESH_ERROR_SEC
    return when {
        mqtt.connected && fresh && MqttLinkText.isSecondaryError(mqtt.errorText) -> DiagnosticsLine(
            DiagnosticsLevel.INFO,
            "Брокер",
            "на связи, подтверждена $ackAgo · ${mqtt.path}; резервный канал сейчас недоступен " +
                "(${MqttLinkText.humanAgo(mqtt.errorAgoSec ?: 0)}), основной работает и резерв вернётся сам",
        )
        mqtt.connected && fresh -> DiagnosticsLine(
            DiagnosticsLevel.WARN,
            "Брокер",
            "на связи, подтверждена $ackAgo · ${mqtt.path}; " +
                "${MqttLinkText.humanAgo(mqtt.errorAgoSec ?: 0)} была ошибка: " +
                MqttLinkText.humanError(mqtt.errorText),
        )
        mqtt.connected -> DiagnosticsLine(
            DiagnosticsLevel.OK,
            "Брокер",
            "на связи, подтверждена $ackAgo · ${mqtt.path}",
        )
        mqtt.connAckAgoSec != null -> DiagnosticsLine(
            DiagnosticsLevel.WARN,
            "Брокер",
            "был перебой ${MqttLinkText.humanAgo(mqtt.errorAgoSec ?: 0)} — подключаемся сами · ${mqtt.path}",
        )
        mqtt.errorAgoSec != null -> DiagnosticsLine(
            DiagnosticsLevel.WARN,
            "Брокер",
            "нет ответа ${MqttLinkText.humanAgo(mqtt.errorAgoSec)} " +
                "(${MqttLinkText.humanError(mqtt.errorText)}) · ${mqtt.path}",
        )
        else -> DiagnosticsLine(DiagnosticsLevel.INFO, "Брокер", "подключаемся… · ${mqtt.path}")
    }
}

/** Ошибка брокера свежая — её показываем в сводке, даже если связь уже есть. */
internal const val FRESH_ERROR_SEC = 300
