package com.vladimir.messenger.data.diagnostics

/**
 * Разбивка своего резерва ядра по важности — чтение и объяснение.
 *
 * Зачем отдельным файлом. Ядро печатает в сводке очереди
 * `по-важности=[пробуждение 10, личное 323, прочее 54]` с 2026-11-17, а отчёт
 * её не читал. В серии 2026-11-22 (`сервер7`) стояло
 * `своё ждёт получателя=500` при `предел-своих=1000` и 12 получателях, и по
 * отчёту нельзя было понять, чем занят резерв: перепиской, адресами побудки или
 * пакетами передачи. Число 500 принималось за предел ОДНОГО собеседника, хотя
 * это сумма по всем.
 *
 * Без разбивки нельзя проверить и правку вытеснения в
 * `rust-core/src/network/traffic_priority.rs`: «переписка больше не уступает
 * адресу» видно только как падение доли `пробуждение` и рост доли `личное` при
 * той же сумме.
 *
 * Живёт рядом с `DiagnosticsReport`, а не внутри: тот упёрся в потолок размера
 * (`scripts/ci/check-god-files.py`), а правило репозитория — новый код рядом
 * отдельным файлом, а не в god-файле.
 */

/** Маркер разбивки в строке сводки ядра. */
private const val BY_CLASS_MARKER = "по-важности=["

/** Строка сводки очереди в журнале ядра. */
private const val QUEUE_STATS_MARKER = "Relay-очередь: своих="

/** Предел длины разбивки: строка отчёта, а не место для произвольного текста. */
private const val BY_CLASS_MAX_CHARS = 200

/**
 * Содержимое `по-важности=[…]` из последней сводки ядра.
 *
 * Возвращается только корректная разбивка («слово число» через запятую) и
 * только если она короткая: это отчёт, а не канал для чужих данных. Не
 * разобралось или ядро старой сборки поле не печатает — `null`, без выдуманных
 * нулей.
 */
fun parseRelayQueueByClass(lines: List<String>): String? {
    for (line in lines.asReversed()) {
        if (!line.contains(QUEUE_STATS_MARKER)) continue
        val start = line.indexOf(BY_CLASS_MARKER)
        if (start < 0) continue
        val end = line.indexOf(']', start)
        if (end < 0) continue
        val inner = line.substring(start + BY_CLASS_MARKER.length, end).trim()
        if (inner.length !in 1..BY_CLASS_MAX_CHARS) return null
        val wellFormed = inner.split(',').all { entry ->
            val parts = entry.trim().split(' ')
            parts.size == 2 && parts[1].toLongOrNull() != null
        }
        return if (wellFormed) inner else null
    }
    return null
}

/**
 * Строка подробного отчёта «очередь ядра: своё ждёт получателя=…».
 *
 * Вынесена из `DiagnosticsReport` вместе с разбивкой: файл упёрся в потолок
 * размера, а правило репозитория — новый код рядом отдельным файлом.
 *
 * Название историческое: число — сумма своих записей по всем получателям.
 * Рядом с ним печатается разбивка по важности, если ядро её сообщило; если нет,
 * отдельной строкой сказано, что причина по одному числу не устанавливается
 * (серия 2026-11-22, `сервер7`: 500 при `предел-своих=1000` и 12 получателях).
 */
internal fun StringBuilder.appendOwnQueueWaiting(facts: DiagnosticsFacts) {
    appendLine(
        "очередь ядра: своё ждёт получателя=" +
            (facts.relayQueueOwn?.toString() ?: "нет данных") +
            (facts.relayQueueOwnSignals?.let { " · отдельно сигналов и пакетов=$it" } ?: "") +
            (facts.relayQueueOwnLimit?.let { " · предел-своих=$it" } ?: "") +
            // Возраст печатаем как везде в отчёте («1 дн 0 ч»), а не сырыми
            // секундами: «86400с» владельцу ничего не говорит.
            (facts.relayQueueOwnOldestSecs?.let { " · старейшее-своё=${DiagnosticsReport.formatDuration(it * 1000L)}" } ?: "") +
            byClassReportSuffix(facts.relayQueueByClass) +
            (if (facts.relayQueueOwn != null) if (facts.relayQueuePolled) " (снимок ядра при снятии отчёта)" else " (последняя сводка logcat)" else ""),
    )
    ownQueueWithoutBreakdownNote(facts.relayQueueOwn, facts.relayQueueByClass)?.let { appendLine(it) }
    ownAddressOnlyNote(facts.relayQueueOwn, facts.relayQueueByClass)?.let { appendLine(it) }
}

/**
 * Сколько своих записей — адрес ящика (`пробуждение`), а не переписка.
 *
 * Из разбивки `по-важности=[пробуждение N, личное M, …]`, которую печатает
 * ядро. Числа в отчёте 2026-12-03 (CUBOT KINGKONG X: `своё ждёт получателя=52`,
 * 10 получателей, ни одного прямого соседа) не говорили, ждёт ли телефон
 * недоставленных сообщений или только не может назвать собеседникам свой
 * адрес. Это разные поломки: первую лечит доставка, вторую — новое объявление
 * эпохи, и лечить их одним числом нельзя.
 */
internal fun ownAddressWaiting(byClass: String?): Long? {
    if (byClass == null) return null
    return byClass.split(',').firstNotNullOfOrNull { entry ->
        val parts = entry.trim().split(' ')
        if (parts.size == 2 && parts[0] == "пробуждение") parts[1].toLongOrNull() else null
    }
}

/**
 * Подсказка, когда ждут именно адреса, а переписки в резерве нет.
 *
 * Адрес, застрявший в очереди, означает не «сообщение не доставлено», а «этот
 * телефон ещё не назвал собеседнику свою эпоху, поэтому его нельзя разбудить и
 * нельзя записать в его mailbox». Прямые соседи при этом могут быть нулём, а
 * регистрация — свежей; в отчётах именно так и выглядело `no_peer_epoch`.
 */
internal fun ownAddressOnlyNote(own: Long?, byClass: String?): String? {
    val addresses = ownAddressWaiting(byClass) ?: return null
    if (addresses <= 0L) return null
    val personal = byClass?.split(',')?.firstNotNullOfOrNull { entry ->
        val parts = entry.trim().split(' ')
        if (parts.size == 2 && parts[0] == "личное") parts[1].toLongOrNull() else null
    } ?: 0L
    if (personal > 0L) return null
    return "  ↳ в резерве только адреса (пробуждение $addresses): телефон пока не передал " +
        "собеседникам свою эпоху — это не недоставленные сообщения; нужен анонс, " +
        "а не повторная отправка"
}

/** Разбивка в строке подробного отчёта; пустая строка, если её нет. */
internal fun byClassReportSuffix(byClass: String?): String =
    byClass?.let { " · по-важности=[$it]" } ?: ""

/** Разбивка в краткой сводке; пустая строка, если её нет. */
internal fun byClassSummarySuffix(byClass: String?): String =
    byClass?.let { " · по-важности [$it]" } ?: ""

/**
 * Пометка к числу «своё ждёт получателя», когда разбивки нет.
 *
 * Название историческое и читается неверно — это видно по разбору серии
 * 2026-11-22: число означает СУММУ своих записей по ВСЕМ получателям
 * (`RelayQueue::stats().own`), а не предел одного собеседника. Пока разбивки
 * нет, причину по одному числу установить нельзя, и это сказано прямо.
 */
internal fun ownQueueWithoutBreakdownNote(own: Long?, byClass: String?): String? =
    if (own != null && byClass == null) {
        "  ↳ это сумма своих записей по всем получателям, а не предел одного; " +
            "чем именно занят резерв (переписка/адреса/пакеты), ядро этой сборки не сообщило"
    } else {
        null
    }
