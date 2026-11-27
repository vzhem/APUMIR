package com.vladimir.messenger.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationPreferencesTest {
    @Test fun defaultsAreStaticAndAutomaticSavingRequiresConsent() {
        val defaults = AnimationPreferences()
        assertEquals(AnimationPreferences.all(false), defaults)
        assertFalse(defaults.autoSaving)
        assertFalse(defaults.stopStoryVideo)
        assertFalse(defaults.deleteParticles)
        assertEquals(30, defaults.batteryThreshold)
    }

    @Test fun savingAppliesBelowChosenThresholdWithoutOverwritingChoices() {
        val chosen = AnimationPreferences.all(true).copy(autoSaving = true, batteryThreshold = 30)
        assertTrue(chosen.effective(31).allEnabled)
        assertTrue(chosen.effective(30).allEnabled)
        assertFalse(chosen.effective(29).allEnabled)
        assertFalse(chosen.effective(29).deleteParticles)
        assertTrue(chosen.effective(30).deleteParticles)
        assertEquals(chosen.withAllEffects(false), chosen.effective(0))
        assertEquals(chosen, chosen.effective(31))
        assertEquals(chosen, chosen.effective(null))
        assertTrue(chosen.copy(autoSaving = false).effective(1).allEnabled)
        assertFalse(chosen.copy(batteryThreshold = 50).effective(49).allEnabled)
    }

    @Test fun presetsDoNotAlterBatteryPreferences() {
        val chosen = AnimationPreferences(autoSaving = true, batteryThreshold = 42)
        assertEquals(chosen.copy(autoSaving = true, batteryThreshold = 42), chosen.withAllEffects(true).withAllEffects(false))
    }
    @Test fun stoppingStoryVideosIsAnIndependentPersistentChoice() {
        val chosen = AnimationPreferences(stopStoryVideo = true, autoSaving = true)
        assertTrue(chosen.withAllEffects(true).stopStoryVideo)
        assertTrue(chosen.withAllEffects(false).stopStoryVideo)
        assertTrue(chosen.effective(0).stopStoryVideo)
        assertFalse(chosen.copy(stopStoryVideo = false).effective(0).stopStoryVideo)
    }

}
