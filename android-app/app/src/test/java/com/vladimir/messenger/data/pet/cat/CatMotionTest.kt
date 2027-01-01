package com.vladimir.messenger.data.pet.cat

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatMotionTest {
    private val clip = CatClip(
        view = CatView.FRONT,
        durationSec = 1f,
        loop = false,
        knocks = emptyList(),
        tracks = mapOf("x" to floatArrayOf(0f, 10f, 20f), "eyes" to floatArrayOf(0f, 1f, 0f)),
    )

    @Test
    fun samplingInterpolatesButEyesStayDiscrete() {
        val pose = clip.sample(fps = 2, timeSec = 0.25f)
        assertEquals(5f, pose.getValue("x"), 0.001f)
        assertEquals(0f, pose.getValue("eyes"), 0f)
        assertEquals(20f, clip.sample(2, 9f).getValue("x"), 0.001f)
    }

    @Test
    fun blendMovesSmoothlyAndScaleDefaultsToOne() {
        val mid = blendPose(mapOf("sx" to 2f), emptyMap(), 0.5f)
        assertEquals(1.5f, mid.getValue("sx"), 0.001f)
        assertEquals(mapOf("x" to 1f), blendPose(emptyMap(), mapOf("x" to 1f), 1f))
    }

    @Test
    fun behaviourNeverRepeatsAndUsesDances() {
        val random = Random(7)
        var previous = "walk"
        val seen = mutableSetOf<String>()
        repeat(2_000) {
            val next = CatBehavior.pickRoutine(random, previous)
            assertNotEquals(previous, next)
            seen += next
            previous = next
        }
        assertTrue(seen.containsAll(CatBehavior.DANCES))
        assertTrue(seen.containsAll(listOf("walk", "sleep", "knock", "yarn", "peek")))
    }

    @Test
    fun calmClipsDrawLessOften() {
        assertTrue(CatBehavior.frameDelayMs("sleep") > CatBehavior.frameDelayMs("idle"))
        assertTrue(CatBehavior.frameDelayMs("idle") > CatBehavior.frameDelayMs("toctoc"))
    }
}
