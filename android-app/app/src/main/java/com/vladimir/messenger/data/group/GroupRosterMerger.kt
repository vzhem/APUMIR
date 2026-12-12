package com.vladimir.messenger.data.group

/** Merges partial roster snapshots without deleting known members or names. */
internal object GroupRosterMerger {
    fun merge(
        current: List<GroupWire.RosterEntry>,
        incoming: List<GroupWire.RosterEntry>,
    ): List<GroupWire.RosterEntry> {
        val merged = LinkedHashMap<String, GroupWire.RosterEntry>()
        (current + incoming).forEach { entry ->
            if (entry.nodeId.isBlank()) return@forEach
            val previous = merged[entry.nodeId]
            merged[entry.nodeId] = entry.copy(
                displayName = entry.displayName.ifBlank { previous?.displayName.orEmpty() },
                role = entry.role.ifBlank { previous?.role ?: GroupRole.MEMBER },
            )
        }
        return merged.values.toList()
    }
}
