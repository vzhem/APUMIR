package com.vladimir.messenger.data.diagnostics

import java.util.TimeZone

/**
 * Раздел `[окружение]` отчёта «Логи».
 *
 * Вынесен из `DiagnosticsReport.kt` по правилу god-файлов (AGENTS.md п. 8):
 * владелец попросил сразу видеть, чей это лог, а файл стоял на потолоке и
 * новые строки в него писать было нельзя.
 *
 * Первая строка раздела — ярлык владельца (`@ник · имя · позывной`): в пачке
 * логов с пяти телефонов сразу видно, где кто. Если профиль не заполнен,
 * показываем модель устройства.
 */
object EnvironmentReport {

    fun render(facts: DiagnosticsFacts): String = buildString {
        appendLine("[окружение]")
        val owner = facts.ownerLabel?.takeIf { it.isNotBlank() }
        appendLine("это телефон: ${owner ?: facts.device}")
        appendLine("device=${facts.device}")
        appendLine("app=${facts.appVersion}")
        appendLine("android=${facts.androidRelease} (SDK ${facts.androidSdk})")
        appendLine("abi=${facts.abis}")
        appendLine("locale=${facts.locale} · tz=${TimeZone.getDefault().id}")
        appendLine("memory=${facts.memoryUsedMb}/${facts.memoryLimitMb} МиБ (куча приложения: занято/лимит)")
        appendLine("storage_free=${DiagnosticsReport.formatBytes(facts.storageFreeMb * 1024L * 1024L)}")
        appendLine(
            "session_uptime=${DiagnosticsReport.formatDuration((facts.createdAtMs - facts.sessionStartedAtMs).coerceAtLeast(0L))}",
        )
        appendLine()
    }
}
