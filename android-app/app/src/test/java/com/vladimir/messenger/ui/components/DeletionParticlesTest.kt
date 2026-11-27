package com.vladimir.messenger.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionParticlesTest {
    @Test fun particlesRemainBoundedDeterministicAndMoveInAllDirections() {
        val dots = deletionParticles(42)
        assertEquals(1100L, DELETE_PARTICLE_DURATION_MS)
        assertEquals(90, dots.size)
        assertEquals(dots, deletionParticles(42))
        assertTrue(dots.all { it.x in 0f..1f && it.y in 0f..1f && it.velocityX in -1f..1f && it.velocityY in -1f..1f })
        assertTrue(dots.any { it.velocityX < 0f } && dots.any { it.velocityX > 0f })
        assertTrue(dots.any { it.velocityY < 0f } && dots.any { it.velocityY > 0f })
    }
}
