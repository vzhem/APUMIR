package com.vladimir.messenger.data.draft

import android.util.Log

/**
 * Вернуть черновик, когда отправка не удалась. Без «печатает…»: человек не
 * набирает текст, а получает обратно свой же.
 */
internal fun restoreDraft(key: String, text: String) {
    if (key.isBlank() || text.isBlank()) return
    DraftStore.save(key, text)
}

/**
 * Вернуть черновик и отдать текст обратно в поле ввода одной строкой:
 * `copy(draft = restoredDraftText(key, text))`. Нужно там, где места в файле нет.
 */
internal fun restoredDraftText(key: String, text: String): String {
    restoreDraft(key, text)
    return text
}

internal object DraftHealer {

    private const val TAG = "DraftHealer"

    /**
     * Личные чаты списка, у которых последняя строка совпала с черновиком.
     * [extra] - строки групп и каналов: у них свой ключ черновика.
     */
    fun heal(
        chats: List<com.vladimir.messenger.domain.model.Chat>,
        extra: List<DraftLine> = emptyList(),
    ): Int = heal(
        chats.filter { it.contactId.isNotBlank() }.map {
            DraftLine(DraftStore.dmKey(it.contactId), it.lastMessage, it.lastMessageTime)
        } + extra,
    )

    /** Снять зависшие черновики. Возвращает, сколько снято (для лога, без текстов). */
    fun heal(lines: List<DraftLine>): Int {
        if (lines.isEmpty()) return 0
        var removed = 0
        for (line in lines) {
            val key = line.key
            if (key.isBlank()) continue
            val draft = DraftStore.load(key)
            if (draft.isEmpty()) continue
            if (!isStaleDraft(draft, DraftStore.savedAt(key), line.lastMessage, line.lastMessageAtMs)) continue
            DraftStore.clear(key)
            removed++
        }
        if (removed > 0) Log.i(TAG, "снято зависших черновиков: $removed")
        return removed
    }
}
