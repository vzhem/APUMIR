package com.vladimir.messenger.data.pet

/** Pure progression rules shared by local storage, rank calculation, and tests. */
object PetProgressPolicy {
    fun levelFor(points: Int): Int =
        (points.coerceAtLeast(0) / PetProgressStore.POINTS_PER_LEVEL + 1)
            .coerceIn(1, PetProgressStore.MAX_LEVEL)

    fun pointsIntoLevel(points: Int): Int =
        if (points.coerceAtLeast(0) >= PetProgressStore.MAX_POINTS) 0
        else points.coerceAtLeast(0) % PetProgressStore.POINTS_PER_LEVEL

    /** Earned levels remain part of rank if the optional pet UI is later disabled. */
    fun rankBonus(points: Int): Int =
        (levelFor(points) - 1).coerceIn(0, PetProgressStore.MAX_LEVEL - 1)
}
