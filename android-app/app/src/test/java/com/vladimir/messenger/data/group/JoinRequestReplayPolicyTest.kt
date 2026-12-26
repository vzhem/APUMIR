package com.vladimir.messenger.data.group

import org.junit.Assert.*
import org.junit.Test

class JoinRequestReplayPolicyTest {
    @Test fun newerRequestWorksEvenWithStaleMemberAndUnrelatedAdminClock() {
        for (member in listOf(false, true)) {
            assertFalse(JoinRequestReplayPolicy.shouldIgnore(100, 101, "APPROVED", member))
        }
    }

    @Test fun delayedAndLegacyRetriesNeverReplaceStampedState() {
        for (status in listOf("PENDING", "APPROVED", "REJECTED")) {
            for (stamp in listOf(0L, 99L, 100L)) {
                assertTrue(JoinRequestReplayPolicy.shouldIgnore(100, stamp, status, true))
            }
        }
        assertTrue(JoinRequestReplayPolicy.shouldIgnore(0, 0, "APPROVED", true))
    }

    @Test fun decisionAndStatusKeepTheExactRequestStamp() {
        for (stamp in listOf(0L, 1234567890123L)) {
            val status = GroupWire.parse(GroupWire.buildJoinStatusQuery("g", "u", stamp))
            assertEquals(GroupWire.Packet.JoinStatusQuery("g", "u", stamp), status)
            for (approved in listOf(false, true)) {
                val decision = GroupWire.parse(GroupWire.buildJoinDecision("g", "u", approved, stamp))
                assertEquals(GroupWire.Packet.JoinDecision("g", "u", approved, stamp), decision)
            }
        }
    }

    @Test fun invalidSuffixCannotDowngradeToLegacy() {
        for (bad in listOf("0", "-1", "", "01", "abc", "1|2", "9223372036854775808")) {
            assertNull(GroupWire.parse(GroupWire.buildJoinDecision("g", "u", true) + "|$bad"))
            assertNull(GroupWire.parse(GroupWire.buildJoinStatusQuery("g", "u") + "|$bad"))
            assertNull(GroupWire.parse(GroupWire.buildJoinRequest("g", "n", "") + "|$bad"))
        }
    }
}
