package com.vladimir.messenger.data.group

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAuthorityWireTest {
    @Test fun authorityRoundTripPreservesExplicitZeroMasks() {
        val wire = GroupAuthorityWire.build("g", listOf(
            GroupWire.RosterEntry("admin", "Анна", GroupRole.ADMIN, GroupPermissions.Admin.DEFAULT),
            GroupWire.RosterEntry("legacy-zero", "", GroupRole.ADMIN, 0L),
            GroupWire.RosterEntry("explicit-zero", "", GroupRole.ADMIN,
                GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG),
            GroupWire.RosterEntry("removed", "", GroupRole.MEMBER, 0L),
        ))
        assertTrue(wire.startsWith("${GroupWire.PREFIX}|${GroupAuthorityWire.KIND}|g|"))
        val parsed = GroupWire.parse(wire) as GroupWire.Packet.Roster
        assertEquals(GroupPermissions.Admin.DEFAULT,
            parsed.entries.single { it.nodeId == "admin" }.adminMask)
        assertEquals(0L, parsed.entries.single { it.nodeId == "legacy-zero" }.adminMask)
        assertEquals(GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG,
            parsed.entries.single { it.nodeId == "explicit-zero" }.adminMask)
        assertEquals(GroupRole.MEMBER, parsed.entries.single { it.nodeId == "removed" }.role)
        assertEquals(0L, parsed.entries.single { it.nodeId == "removed" }.adminMask)
        assertEquals(0, parsed.memberCount)
    }

    @Test fun largeSnapshotFitsIndependentPacketsWithoutLosingRoles() {
        val entries = (1..500).map {
            GroupWire.RosterEntry("node-$it", "Имя".repeat(12), GroupRole.ADMIN, GroupPermissions.storedAdminMask(0L))
        } + GroupWire.RosterEntry("demoted", "", GroupRole.MEMBER, 0L)
        val packets = GroupAuthorityWire.buildPackets("g", entries)
        assertTrue(packets.size > 1)
        val decoded = packets.flatMap {
            assertTrue(it.toByteArray().size <= GroupWire.MAX_ENVELOPE_BYTES)
            (GroupWire.parse(it) as GroupWire.Packet.Roster).entries
        }
        assertEquals(entries, decoded)
    }

    @Test fun malformedAuthorityRowsAreRejected() {
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString("a".toByteArray())
        fun packet(row: String) = "${GroupWire.PREFIX}|${GroupAuthorityWire.KIND}|g|$row"
        assertNull(GroupWire.parse(packet("")))
        assertNull(GroupWire.parse(packet("!,,ADMIN,1")))
        assertNull(GroupWire.parse(packet("$id,,OWNER,0")))
        // Задача 84: бит 256 (ASSIGN_RANKS) теперь легален; неизвестный 512 отклоняем.
        assertNull(GroupWire.parse(packet("$id,,ADMIN,512")))
        assertNull(GroupWire.parse(packet(
            "$id,,ADMIN,${GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG or GroupPermissions.Admin.CHANGE_INFO}")))
        assertNull(GroupWire.parse(packet("$id,,MEMBER,1")))
        assertNull(GroupWire.parse(packet("$id,,ADMIN,1;$id,,ADMIN,1")))
    }
}
