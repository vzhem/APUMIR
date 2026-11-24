package com.vladimir.messenger.service

/**
 * Что человеку сказать после нажатия «Проверить новую версию».
 *
 * Правило одно: про «обновлений нет» можно говорить ТОЛЬКО тогда, когда канал
 * действительно ответил «у вас последняя версия». Любой другой исход (сеть не
 * пустила, у релиза нет файла, отложенная проверка ещё не наступила, рой молчит)
 * — это «проверить не удалось», а не «обновлений нет».
 *
 * Почему это вынесено отдельно (владелец, 2026-11-23). Скриншот телефона на
 * v11.74.563 (это последний выпуск) показывал тост «Обновлений не найдено
 * (соседей в сети нет или они на этой же версии)» — то есть приложение
 * объясняло отсутствие обновления роем, хотя ответ дал официальный сайт
 * (`github_http_status=200`, `last_check_result=up_to_date`), а соседей как раз
 * было 5 в сети. Из такого текста владелец делает вывод, что сломана сеть, и
 * ищет проблему не там. Теперь у подтверждённого «последняя версия» свой текст,
 * и в нём названа версия.
 *
 * Функция чистая: её гоняют обычные JVM-тесты (`UpdateCheckMessageTest`), без
 * Android SDK и без сети.
 */
internal enum class UpdateCheckMessage {
    /** Нашлось и на сайте, и у соседей — человеку нужен выбор, откуда качать. */
    FoundOfficialAndPeers,

    /** Нашлось только в официальном канале. */
    FoundOfficial,

    /** Сайт молчит, но соседи раздают версию новее. */
    FoundPeers,

    /** Канал ответил: эта установка уже на последней версии. */
    UpToDate,

    /** Ни один канал не дал ответа — версию не проверяли. */
    Unreachable,
}

/**
 * @param releaseFound официальный канал (GitHub/relay) вернул версию новее.
 * @param neighborOffers сколько живых предложений от соседей показано сейчас.
 * @param outcome итог проверки из [UpdateDiagnosticsStore] (`up_to_date`,
 *   `network_error`, `fallback_not_due`, `asset_missing`, `unavailable`…).
 *   Пустая строка — проверка не оставила следа; это тоже «не проверяли».
 */
internal fun updateCheckMessage(
    releaseFound: Boolean,
    neighborOffers: Int,
    outcome: String,
): UpdateCheckMessage = when {
    releaseFound && neighborOffers > 0 -> UpdateCheckMessage.FoundOfficialAndPeers
    releaseFound -> UpdateCheckMessage.FoundOfficial
    neighborOffers > 0 -> UpdateCheckMessage.FoundPeers
    outcome == "up_to_date" -> UpdateCheckMessage.UpToDate
    else -> UpdateCheckMessage.Unreachable
}
