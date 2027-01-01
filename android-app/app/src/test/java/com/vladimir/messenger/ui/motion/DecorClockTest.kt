package com.vladimir.messenger.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecorClockTest {
    @Test fun phaseWrapsInsideTheUnitInterval() {
        assertEquals(0f, DecorClock.phase(0, 1000), 0f)
        assertEquals(0.5f, DecorClock.phase(2500, 1000), 0f)
        assertEquals(0f, DecorClock.phase(5, 0), 0f)
    }

    @Test fun independentLoopsAlignToOneGrid() {
        for (now in 0L..200L) {
            val wait = DecorClock.delayToNextTick(now)
            assertTrue(wait in 1L..DecorClock.FRAME_MS)
            assertEquals(0L, (now + wait) % DecorClock.FRAME_MS)
        }
    }

    @Test fun systemSavingSignalsAreStillOptIn() {
        val manual = AnimationPreferences.all(true)
        assertFalse(manual.savingActive(5, powerSave = true, thermalHot = true))
        val auto = manual.copy(autoSaving = true)
        assertTrue(auto.savingActive(90, powerSave = true))
        assertTrue(auto.savingActive(null, thermalHot = true))
        assertFalse(auto.savingActive(90))
        assertFalse(auto.effective(90, powerSave = true).allEnabled)
    }
}
