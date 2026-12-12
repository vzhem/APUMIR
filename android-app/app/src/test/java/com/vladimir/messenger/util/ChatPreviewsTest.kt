package com.vladimir.messenger.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPreviewsTest {
    @Test
    fun `delivery acknowledgements are service packets even with whitespace`() {
        assertTrue(ChatPreviews.isServicePacket("ack|c8f779c4-32ba-4bbd-a273-4f8a39cbeb90"))
        assertTrue(ChatPreviews.isServicePacket("  ack|c8f779c4-32ba-4bbd-a273-4f8a39cbeb90  "))
        // Any reserved ACK prefix is blocked from persistence, even if malformed;
        // only a parsed ACK is allowed to update an outgoing delivery status.
        assertTrue(ChatPreviews.isServicePacket("ack|"))
    }

    @Test
    fun `ordinary text mentioning ack is not classified as a service packet`() {
        assertFalse(ChatPreviews.isServicePacket("acknowledgement received"))
        assertFalse(ChatPreviews.isServicePacket("The prefix ack| is reserved"))
        assertFalse(ChatPreviews.isServicePacket("hello"))
    }

    @Test
    fun `voice file names in old file previews become a human label`() {
        val bars = "0".repeat(VoiceNote.BARS)
        assertTrue(
            ChatPreviews.human("🎵 voice_${bars}_14.m4a (24.0 КБ)") == "Голосовое сообщение",
        )
        assertTrue(
            ChatPreviews.human("🎵 voice_${bars}_14.m4a", voiceLabel = "Voice message") == "Voice message",
        )
    }

    @Test
    fun `video note filenames become a human preview and regular videos stay unchanged`() {
        val file = "🎬 ${VideoNote.fileName("01234567-abcd-4abc-8abc-0123456789ab")} (2.0 МБ)"
        assertTrue(ChatPreviews.human(file, videoNoteLabel = "Video message") == "Video message")
        assertTrue(ChatPreviews.human("🎬 holiday.mp4 (2.0 МБ)", videoNoteLabel = "Video message") == "Video message")
        assertTrue(ChatPreviews.human("📎 report.pdf (2.0 МБ)") == "📎 report.pdf (2.0 МБ)")
        assertFalse(VideoNote.isVideoNote("holiday.mp4"))
    }
}
