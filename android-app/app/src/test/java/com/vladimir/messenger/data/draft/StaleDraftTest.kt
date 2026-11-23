package com.vladimir.messenger.data.draft

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Владелец 2026-11-23: в списке чатов висело «Черновик: просыпайся» у четырёх
 * собеседников, хотя сообщения давно ушли. Правило обязано снимать такие
 * записи и не трогать живой набор текста.
 */
class StaleDraftTest {

    private val savedAt = 1_700_000_000_000L

    @Test
    fun `draft that equals the newest sent line is stale`() {
        assertTrue(isStaleDraft("просыпайся", savedAt, "просыпайся", savedAt + 1_000L))
        // Отправка случилась позже, но текст с пробелами по краям - тот же.
        assertTrue(isStaleDraft("  просыпайся ", savedAt, "просыпайся", savedAt + 60_000L))
    }

    @Test
    fun `old drafts without a save time are healed by text match only`() {
        assertTrue(isStaleDraft("просыпайся", 0L, "просыпайся", 0L))
        // Текста в переписке нет - запись остаётся: это настоящий черновик.
        assertFalse(isStaleDraft("просыпайся", 0L, "доброе утро", 0L))
    }

    @Test
    fun `live typing is never dropped`() {
        // Человек начал печатать ПОСЛЕ последней строки - черновик живой, даже
        // если текст совпал с чем-то из старой переписки.
        assertFalse(isStaleDraft("просыпайся", savedAt, "просыпайся", savedAt - 1_000L))
        assertFalse(isStaleDraft("ок", savedAt, "ок", 0L))
    }

    @Test
    fun `different text and empty drafts are untouched`() {
        assertFalse(isStaleDraft("просыпайся", savedAt, "просыпайся, солнце", savedAt + 5_000L))
        assertFalse(isStaleDraft("", savedAt, "", savedAt + 5_000L))
        assertFalse(isStaleDraft("   ", savedAt, null, null))
    }
}
