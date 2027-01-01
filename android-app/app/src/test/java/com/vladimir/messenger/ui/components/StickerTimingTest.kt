package com.vladimir.messenger.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class StickerTimingTest {
    @Test fun loopKeepsTheSourceDuration() {
        val count = stickerFrameCount(3000)
        assertEquals(12, count)
        assertEquals(3000L, count * stickerFrameDelayMs(3000, count))
    }

    @Test fun shortClipsNeverTickFasterThanTheFloor() {
        assertEquals(4, stickerFrameCount(200))
        assertEquals(90L, stickerFrameDelayMs(200, 4))
    }
}
