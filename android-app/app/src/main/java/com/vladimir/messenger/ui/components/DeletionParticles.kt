package com.vladimir.messenger.ui.components

import kotlin.random.Random

internal const val DELETE_PARTICLE_DURATION_MS = 1100L
internal data class DeletionParticle(val x: Float, val y: Float, val velocityX: Float, val velocityY: Float, val tone: Float)

/** Bounded, deterministic particles; independent of delivery, bitmaps and message content. */
internal fun deletionParticles(seed: Int): List<DeletionParticle> {
    val random = Random(seed)
    return List(90) {
        DeletionParticle(random.nextFloat(), random.nextFloat(),
            (random.nextFloat() * 2f - 1f), (random.nextFloat() * 2f - 1f), random.nextFloat())
    }
}
