package com.vladimir.messenger.data.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAlertUpdateTest {
    @Test
    fun `count suffix appears only for multiple unread`() {
        assertEquals("", ChatAlertUpdate.countSuffix(0))
        assertEquals("", ChatAlertUpdate.countSuffix(1))
        assertEquals(" (2)", ChatAlertUpdate.countSuffix(2))
        assertEquals(" (37)", ChatAlertUpdate.countSuffix(37))
    }

    @Test
    fun `same active text is a quiet repeat`() {
        assertTrue(ChatAlertUpdate.isRepeatOfActive("да", "да"))
        assertTrue(ChatAlertUpdate.isRepeatOfActive("Server3: да", "Server3: да"))
    }

    @Test
    fun `changed text alerts again`() {
        assertFalse(ChatAlertUpdate.isRepeatOfActive("да", "нет"))
        assertFalse(ChatAlertUpdate.isRepeatOfActive(null, "да"))
    }
}
