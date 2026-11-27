package com.vladimir.messenger.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarVideoBudgetTest {
    @Test fun capacityIsBoundedAndReleasedSlotsMoveToNextVisibleAvatar() {
        val budget = AvatarVideoBudget(2)
        val a = Any(); val b = Any(); val c = Any()
        budget.acquire(a); budget.acquire(b); budget.acquire(c); budget.acquire(a)
        assertTrue(budget.allowed(budget.waiting.value, a))
        assertTrue(budget.allowed(budget.waiting.value, b))
        assertFalse(budget.allowed(budget.waiting.value, c))
        budget.release(a)
        assertTrue(budget.allowed(budget.waiting.value, c))
        budget.release(c); budget.release(b)
        assertTrue(budget.waiting.value.isEmpty())
    }
}
