package com.vladimir.messenger.data.call

import com.vladimir.messenger.data.call.CallLogMarker.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallLogMarkerTest {

    // ── Маркер: сборка и разбор ─────────────────────────────────────────────

    @Test
    fun roundTrip() {
        val entry = CallLogMarker.Entry(Kind.OUT, 125, video = false)
        val wire = CallLogMarker.build(entry.kind, entry.durationSec, entry.video)
        assertEquals("APUCALLLOG1|out|125|0", wire)
        assertEquals(entry, CallLogMarker.parse(wire))
    }

    @Test
    fun roundTripVideoMissed() {
        val wire = CallLogMarker.build(Kind.MISSED, 0, video = true)
        assertEquals(CallLogMarker.Entry(Kind.MISSED, 0, video = true), CallLogMarker.parse(wire))
    }

    @Test
    fun parseRejectsForeignAndBroken() {
        assertNull(CallLogMarker.parse(null))
        assertNull(CallLogMarker.parse("обычный текст"))
        assertNull(CallLogMarker.parse("APUCALL1|offer|abc")) // сигнализация — не запись
        assertNull(CallLogMarker.parse("APUCALLLOG1|out|10"))
        assertNull(CallLogMarker.parse("APUCALLLOG1|out|10|0|лишнее"))
        assertNull(CallLogMarker.parse("APUCALLLOG1|unknown|10|0"))
        assertNull(CallLogMarker.parse("APUCALLLOG1|out|-1|0"))
        assertNull(CallLogMarker.parse("APUCALLLOG1|out|10|2"))
    }

    @Test
    fun buildClampsNegativeDuration() {
        assertEquals("APUCALLLOG1|in|0|0", CallLogMarker.build(Kind.IN, -5, video = false))
    }

    // ── Подписи и длительность ──────────────────────────────────────────────

    @Test
    fun formatDuration() {
        assertEquals("0:00", CallLogMarker.formatDuration(0))
        assertEquals("0:09", CallLogMarker.formatDuration(9))
        assertEquals("2:15", CallLogMarker.formatDuration(135))
        assertEquals("59:59", CallLogMarker.formatDuration(3599))
        assertEquals("1:00:00", CallLogMarker.formatDuration(3600))
        assertEquals("1:02:15", CallLogMarker.formatDuration(3735))
    }

    @Test
    fun previewLabels() {
        assertEquals(
            "📞 Исходящий звонок · 2:15",
            CallLogMarker.Entry(Kind.OUT, 135, video = false).previewLabel(),
        )
        assertEquals(
            "📞 Исходящий звонок",
            CallLogMarker.Entry(Kind.OUT, 0, video = false).previewLabel(),
        )
        assertEquals(
            "📵 Пропущенный звонок",
            CallLogMarker.Entry(Kind.MISSED, 0, video = false).previewLabel(),
        )
    }

    // ── Классификация исхода ────────────────────────────────────────────────

    @Test
    fun classifyAnsweredByDirection() {
        assertEquals(Kind.OUT, classifyCallLog(outgoing = true, sawActive = true, endText = "Завершён"))
        assertEquals(Kind.IN, classifyCallLog(outgoing = false, sawActive = true, endText = "Завершён"))
    }

    @Test
    fun classifyUnanswered() {
        // Исходящий без ответа — отменён мной, не ответили или занято: всё «исходящий».
        assertEquals(Kind.OUT, classifyCallLog(outgoing = true, sawActive = false, endText = "Отменён"))
        assertEquals(Kind.OUT, classifyCallLog(outgoing = true, sawActive = false, endText = "Нет ответа"))
        assertEquals(Kind.OUT, classifyCallLog(outgoing = true, sawActive = false, endText = "Занято"))
        // Входящий: протух — пропущенный; нажал красную трубку — отклонён.
        assertEquals(Kind.MISSED, classifyCallLog(outgoing = false, sawActive = false, endText = "Пропущенный"))
        assertEquals(Kind.DECLINED, classifyCallLog(outgoing = false, sawActive = false, endText = "Отклонено"))
        assertEquals(Kind.FAILED, classifyCallLog(outgoing = false, sawActive = false, endText = "Не удалось соединить"))
    }
}
