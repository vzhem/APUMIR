package com.vladimir.messenger.data.group

/** Packet fanout preserves old-client kick behavior while newer clients order state by version. */
internal object GroupBlockMutationPublisher {
    data class Packets(val broadcast: List<String>, val direct: List<String>)

    fun packets(groupId: String, nodeId: String, banned: Boolean, eventAtMs: Long): Packets {
        val versioned = GroupBlockMutationWire.build(groupId, nodeId, banned, eventAtMs)
        return if (banned) {
            val legacyKick = GroupWire.buildKick(groupId, nodeId)
            Packets(
                broadcast = listOf(versioned, legacyKick),
                direct = listOf(versioned, legacyKick),
            )
        } else {
            Packets(broadcast = listOf(versioned), direct = listOf(versioned))
        }
    }

    suspend fun publish(
        groupId: String,
        nodeId: String,
        packets: Packets,
        broadcast: suspend (groupId: String, envelope: String) -> Unit,
        deliver: suspend (groupId: String, envelope: String, recipient: String) -> Unit,
        reportFailure: (String) -> Unit,
    ) {
        packets.broadcast.forEach { envelope ->
            runCatching { broadcast(groupId, envelope) }
                .onFailure { reportFailure("group block broadcast failed: ${it.message}") }
        }
        packets.direct.forEach { envelope ->
            runCatching { deliver(groupId, envelope, nodeId) }
                .onFailure { reportFailure("group block direct delivery failed: ${it.message}") }
        }
    }
}
