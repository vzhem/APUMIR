package com.vladimir.messenger.data.pet

import org.junit.Assert.assertEquals
import org.junit.Test

class PetProgressPolicyTest {
    @Test
    fun everyHundredPointsUnlocksNextOfThreeLevels() {
        assertEquals(1, PetProgressPolicy.levelFor(0))
        assertEquals(1, PetProgressPolicy.levelFor(99))
        assertEquals(2, PetProgressPolicy.levelFor(100))
        assertEquals(2, PetProgressPolicy.levelFor(199))
        assertEquals(3, PetProgressPolicy.levelFor(200))
        assertEquals(3, PetProgressPolicy.levelFor(10_000))
    }

    @Test
    fun eachLevelHasItsOwnPetUnlockedInOrder() {
        assertEquals(1, PetProgressStore.unlockLevelFor(PetProgressStore.PET_GINGER_CAT))
        assertEquals(2, PetProgressStore.unlockLevelFor(PetProgressStore.PET_SUNBEAM))
        assertEquals(3, PetProgressStore.unlockLevelFor(PetProgressStore.PET_SKY_DRAGON))
    }

    @Test
    fun eachUnlockedLevelAddsOneRankAndEarnedBonusIsPermanent() {
        assertEquals(0, PetProgressPolicy.rankBonus(0))
        assertEquals(1, PetProgressPolicy.rankBonus(100))
        assertEquals(2, PetProgressPolicy.rankBonus(200))
    }

    @Test
    fun pointsIntoLevelStopsAtMaximum() {
        assertEquals(99, PetProgressPolicy.pointsIntoLevel(99))
        assertEquals(0, PetProgressPolicy.pointsIntoLevel(100))
        assertEquals(0, PetProgressPolicy.pointsIntoLevel(PetProgressStore.MAX_POINTS))
    }
}
