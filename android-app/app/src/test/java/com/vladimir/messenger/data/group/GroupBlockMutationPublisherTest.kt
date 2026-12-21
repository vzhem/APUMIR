package com.vladimir.messenger.data.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupBlockMutationPublisherTest {
    @Test fun banKeepsLegacyKickAndAddsVersionedStateForPeersAndTarget() {
        val packets = GroupBlockMutationPublisher.packets("g", "member", true, 101L)
        assertEquals(2, packets.broadcast.size)
        assertEquals(2, packets.direct.size)
        assertTrue(GroupWire.parse(packets.broadcast[0]) is GroupWire.Packet.BlockMutation)
        assertTrue(GroupWire.parse(packets.broadcast[1]) is GroupWire.Packet.Kick)
        assertTrue(GroupWire.parse(packets.direct[0]) is GroupWire.Packet.BlockMutation)
        assertTrue(GroupWire.parse(packets.direct[1]) is GroupWire.Packet.Kick)
    }

    @Test fun unbanOnlyClearsStateAndTargetsThePreviouslyBlockedDevice() {
        val packets = GroupBlockMutationPublisher.packets("g", "member", false, 102L)
        assertEquals(1, packets.broadcast.size)
        assertEquals(1, packets.direct.size)
        val broadcast = GroupWire.parse(packets.broadcast.single()) as GroupWire.Packet.BlockMutation
        val direct = GroupWire.parse(packets.direct.single()) as GroupWire.Packet.BlockMutation
        assertFalse(broadcast.banned)
        assertFalse(direct.banned)
        assertEquals(102L, direct.eventAtMs)
    }
}
