package com.vladimir.messenger.data.draft

/** Строка списка, по которой видно, что черновик уже не нужен. */
internal data class DraftLine(
    val key: String,
    val lastMessage: String?,
    val lastMessageAtMs: Long?,
)

/**
 * Зависшие черновики. Владелец 2026-11-23: в списке чатов у четырёх
 * собеседников висело «Черновик: просыпайся», хотя сообщения давно ушли.
 *
 * Причина в отправке: черновик снимался только в колбэке успеха, а экран можно
 * закрыть раньше — `viewModelScope` отменяется, колбэк не выполняется, запись
 * остаётся навсегда. Сама отправка теперь снимает черновик сразу (см.
 * `ChatDetailViewModel.onSendMessage`), а этот файл лечит уже застрявшие: если
 * самая новая строка переписки совпадает с черновиком по тексту и появилась
 * ПОСЛЕ его записи — черновик снимается.
 *
 * Правило намеренно узкое: живой набор (черновик новее последней строки) не
 * трогается, чужой текст тоже. Функция чистая — проверяется JVM-тестами.
 */
internal fun isStaleDraft(
    draft: String,
    draftSavedAtMs: Long,
    lastMessage: String?,
    lastMessageAtMs: Long?,
): Boolean {
    val text = draft.trim()
    if (text.isEmpty()) return false
    if (lastMessage?.trim() != text) return false
    // Отметка времени появилась позже самих черновиков: у старой записи её нет,
    // и там решает только совпадение текста (иначе застрявшие не вылечить).
    if (draftSavedAtMs <= 0L) return true
    return (lastMessageAtMs ?: 0L) >= draftSavedAtMs
}
