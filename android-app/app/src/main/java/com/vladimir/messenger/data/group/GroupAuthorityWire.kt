package com.vladimir.messenger.data.group

import java.nio.charset.StandardCharsets
import java.util.Base64

/** Versioned roster extension carrying authority-controlled admin masks. */
internal object GroupAuthorityWire {
    const val KIND = "roles2"

    fun build(groupId: String, entries: List<GroupWire.RosterEntry>): String =
        buildPackets(groupId, entries).singleOrNull() ?: error("authority roster requires multiple packets")

    fun buildPackets(groupId: String, entries: List<GroupWire.RosterEntry>): List<String> {
        require(groupId.isNotBlank()) { "blank authority group id" }
        require(entries.isNotEmpty()) { "empty authority roster" }
        require(entries.distinctBy { it.nodeId }.size == entries.size) { "duplicate authority roster node" }
        val header = "${GroupWire.PREFIX}|$KIND|$groupId|"
        val capacity = GroupWire.MAX_ENVELOPE_BYTES - header.toByteArray(StandardCharsets.UTF_8).size
        val packets = mutableListOf<String>()
        val rows = StringBuilder()
        for (entry in entries) {
            require(entry.nodeId.isNotBlank()) { "blank authority roster node" }
            val mask = requireNotNull(entry.adminMask) { "missing authority mask" }
            require(isValidEntry(entry.role, mask)) { "invalid authority role or mask" }
            // Base64url, validated role and decimal mask are ASCII.
            val row = "${encode(entry.nodeId)},${encode(entry.displayName)},${entry.role},$mask"
            require(row.length <= capacity) { "authority row too large" }
            if (rows.isNotEmpty() && rows.length + 1 + row.length > capacity) {
                packets.add(header + rows)
                rows.clear()
            }
            if (rows.isNotEmpty()) rows.append(';')
            rows.append(row)
        }
        packets.add(header + rows)
        return packets
    }

    fun parse(groupId: String, csv: String): GroupWire.Packet.Roster? {
        if (groupId.isBlank() || csv.isBlank()) return null
        val entries = ArrayList<GroupWire.RosterEntry>()
        for (row in csv.split(';')) {
            if (row.isBlank()) continue
            val cells = row.split(',')
            if (cells.size != 4) return null
            val nodeId = decode(cells[0]) ?: return null
            val displayName = decode(cells[1]) ?: return null
            val mask = cells[3].toLongOrNull() ?: return null
            if (nodeId.isBlank() || !isValidEntry(cells[2], mask)) return null
            entries.add(GroupWire.RosterEntry(nodeId, displayName, cells[2], mask))
        }
        if (entries.isEmpty() || entries.distinctBy { it.nodeId }.size != entries.size) return null
        return GroupWire.Packet.Roster(groupId, entries, 0)
    }

    private fun isValidEntry(role: String, mask: Long): Boolean = when (role) {
        GroupRole.ADMIN -> GroupPermissions.validatedAdminAuthorityMask(mask) != null
        GroupRole.MEMBER -> mask == 0L
        else -> false
    }

    private fun encode(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun decode(value: String): String? = try {
        String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        // A malformed encoded cell invalidates the whole authority packet.
        null
    }
}
