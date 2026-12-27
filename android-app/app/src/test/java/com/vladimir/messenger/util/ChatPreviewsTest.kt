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
    fun `group file cards preview by author caption or media label, not filename`() {
        val sha = "a".repeat(64)
        val photo = GroupFileMarker.Info(sha, 1_300_000, "image/png", "Screenshot_20261224-161238.png")
        // Без подписи автора: метка по типу, а не «Screenshot_20261224-…png (1.3 МБ)».
        assertTrue(ChatPreviews.human(GroupFileMarker.compose("", photo)) == "\uD83D\uDDBC Фотография")
        // Со словами автора: в превью идут его слова, как в Telegram.
        assertTrue(
            ChatPreviews.human(GroupFileMarker.compose("Правление и касса не работает", photo)) ==
                "Правление и касса не работает",
        )
        val video = GroupFileMarker.Info(sha, 5_000_000, "video/mp4", "clip.mp4")
        assertTrue(ChatPreviews.human(GroupFileMarker.compose("", video)) == "\uD83C\uDFAC Видео")
        val doc = GroupFileMarker.Info(sha, 2_000_000, "application/pdf", "report.pdf")
        assertTrue(ChatPreviews.human(GroupFileMarker.compose("", doc)) == "📎 report.pdf (1.9 МБ)")
        val gif = GroupFileMarker.Info(sha, 900_000, "image/gif", "anim.gif")
        assertTrue(ChatPreviews.human(GroupFileMarker.compose("", gif))!!.contains("Гифка"))
    }

    @Test
    fun `legacy stored file previews heal by extension`() {
        // Уже лежит в базе тем до исправления: «📎 имя (размер)».
        assertTrue(ChatPreviews.human("📎 Screenshot_20261224-161238.png (1.3 МБ)") == "\uD83D\uDDBC Фотография")
        assertTrue(ChatPreviews.human("📎 IMG_20261221_115611_179.jpg (183.7 КБ)") == "\uD83D\uDDBC Фотография")
        assertTrue(ChatPreviews.human("📎 clip.mp4 (2.0 МБ)") == "\uD83C\uDFAC Видео")
        // Обычный текст человека с похожим хвостом не трогаем без размера/📎.
        assertTrue(ChatPreviews.human("смотри report.pdf завтра") == "смотри report.pdf завтра")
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
