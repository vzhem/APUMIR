package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupBlockMutationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupBlockMutationPolicyTest {
    @Test fun versionsAreMonotonicAcrossEqualOrBackwardLocalClock() {
        val current = GroupBlockMutationEntity("g", "m", 500L, "owner", true)
        assertEquals(501L, GroupBlockMutationPolicy.nextLocalVersion(500L, current))
        assertEquals(501L, GroupBlockMutationPolicy.nextLocalVersion(400L, current))
        assertEquals(700L, GroupBlockMutationPolicy.nextLocalVersion(700L, current))
    }

    @Test fun duplicateAndOutOfOrderEventsCannotUndoTheNewestState() {
        val current = GroupBlockMutationEntity("g", "m", 200L, "owner", false)
        assertFalse(GroupBlockMutationPolicy.accepts(100L, "owner", current))
        assertFalse(GroupBlockMutationPolicy.accepts(200L, "owner", current))
        assertTrue(GroupBlockMutationPolicy.accepts(201L, "owner", current))
    }

    @Test fun sameTimeConflictHasStableActorTieBreak() {
        val current = GroupBlockMutationEntity("g", "m", 200L, "admin-a", true)
        assertFalse(GroupBlockMutationPolicy.accepts(200L, "admin-a", current))
        assertFalse(GroupBlockMutationPolicy.accepts(200L, "admin-0", current))
        assertTrue(GroupBlockMutationPolicy.accepts(200L, "admin-z", current))
    }
}
