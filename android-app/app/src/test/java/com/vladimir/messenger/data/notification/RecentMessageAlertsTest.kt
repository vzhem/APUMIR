package com.vladimir.messenger.data.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Повторная доставка того же текста (старые версии пересылают сообщение
 * новыми id) не должна ни звенеть снова, ни создавать новую строку, пока
 * копии продолжают приходить. Владелец 2026-12-23: «так и приходит одно и
 * тоже сообщение со всплывающим уведомлением».
 */
class RecentMessageAlertsTest {

    private val now = 1_770_000_000_000L

    @Test
    fun `первый текст звенит`() {
        val verdict = RecentMessageAlerts.evaluate("", "key-1", now)
        assertTrue(verdict.isNew)
    }

    @Test
    fun `повтор внутри окна молчит и продлевает тишину`() {
        val first = RecentMessageAlerts.evaluate("", "key-1", now)
        val second = RecentMessageAlerts.evaluate(first.entries, "key-1", now + 60_000)
        assertFalse(second.isNew)
        // Скольжение: копия продлила окно, поэтому и после «исходного»
        // истечения текст всё ещё считается повтором.
        val third = RecentMessageAlerts.evaluate(second.entries, "key-1", now + RecentMessageAlerts.WINDOW_MS - 1_000)
        assertFalse(third.isNew)
    }

    @Test
    fun `через окно после последней копии текст снова новый`() {
        val first = RecentMessageAlerts.evaluate("", "key-1", now)
        val later = RecentMessageAlerts.evaluate(
            first.entries,
            "key-1",
            now + RecentMessageAlerts.WINDOW_MS + 1,
        )
        assertTrue(later.isNew)
    }

    @Test
    fun `разные чаты и отправители независимы`() {
        val chatA = RecentMessageAlerts.fingerprint("chat-a", "sender", "по")
        val chatB = RecentMessageAlerts.fingerprint("chat-b", "sender", "по")
        val senderB = RecentMessageAlerts.fingerprint("chat-a", "other", "по")
        val otherText = RecentMessageAlerts.fingerprint("chat-a", "sender", "поехали")
        assertNotEquals(chatA, chatB)
        assertNotEquals(chatA, senderB)
        assertNotEquals(chatA, otherText)
        val afterOne = RecentMessageAlerts.evaluate("", chatA, now)
        assertFalse(RecentMessageAlerts.evaluate(afterOne.entries, chatA, now + 1_000).isNew)
        assertTrue(RecentMessageAlerts.evaluate(afterOne.entries, chatB, now + 1_000).isNew)
    }

    @Test
    fun `подтверждённый повтор продлевает окно приёма`() {
        // isRepeatArrival продлевает тишину только когда копия действительно
        // повторна (строка-первоисточник уже сохранена). Здесь - та же
        // семантика скольжения, что и у evaluate.
        val first = RecentMessageAlerts.evaluate("", "key-2", now)
        assertTrue(first.isNew)
        val repeat = RecentMessageAlerts.evaluate(first.entries, "key-2", now + 30_000)
        assertFalse(repeat.isNew)
        // Продление: через исходное окно после первой копии текст всё ещё повтор.
        val extended = RecentMessageAlerts.evaluate(repeat.entries, "key-2", now + RecentMessageAlerts.WINDOW_MS - 1)
        assertFalse(extended.isNew)
    }

    @Test
    fun `память ограничена по размеру`() {
        var entries = ""
        for (index in 0 until RecentMessageAlerts.MAX_ENTRIES + 100) {
            entries = RecentMessageAlerts.evaluate(entries, "key-$index", now + index).entries
        }
        val count = entries.split(';').count { it.isNotBlank() }
        assertTrue("entries=$count", count <= RecentMessageAlerts.MAX_ENTRIES)
    }

    @Test
    fun `битые записи не ломают проверку`() {
        val verdict = RecentMessageAlerts.evaluate(";;;no-separator;|notanumber;|;key|12;key-x|", "key-x", now)
        assertEquals(true, verdict.isNew)
    }
}
