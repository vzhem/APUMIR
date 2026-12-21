package com.vladimir.messenger.data.group

/** Compact wire adapter kept separate from the sealed packet catalog. */
internal object GroupBlockMutationWire {
    const val KIND = "block2"

    fun build(groupId: String, nodeId: String, banned: Boolean, eventAtMs: Long): String {
        require(groupId.isNotBlank() && nodeId.isNotBlank() && eventAtMs > 0L)
        return "${GroupWire.PREFIX}|$KIND|$groupId|$nodeId|${if (banned) 1 else 0}|$eventAtMs"
    }

    fun parse(groupId: String, parts: List<String>): GroupWire.Packet.BlockMutation? {
        if (parts.size != 6 || (parts[4] != "0" && parts[4] != "1")) return null
        val nodeId = parts[3]
        val at = parts[5].toLongOrNull() ?: return null
        return if (nodeId.isNotBlank() && at > 0L) {
            GroupWire.Packet.BlockMutation(groupId, nodeId, parts[4] == "1", at)
        } else null
    }
}
