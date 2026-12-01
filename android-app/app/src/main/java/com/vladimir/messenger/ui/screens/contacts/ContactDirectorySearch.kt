package com.vladimir.messenger.ui.screens.contacts

import com.vladimir.messenger.data.local.entity.NicknameEntity
import com.vladimir.messenger.util.ProfileCallsign
import com.vladimir.messenger.util.NodeIds

/** Search the locally received registry, not a global directory. Codes may collide. */
internal fun searchContactDirectory(entries: List<NicknameEntity>, query: String): List<NicknameEntity> {
    val nickname = query.trim().removePrefix("@").trim()
    if (nickname.isBlank()) return emptyList()
    val code = ProfileCallsign.normalizeQuery(query)
    return entries.asSequence()
        .filter { entry ->
            NodeIds.isNodeId(entry.ownerId) && (entry.name.contains(nickname, ignoreCase = true) ||
                (code != null && ProfileCallsign.matches(entry.ownerId, query)))
        }
        .sortedWith(compareBy({ if (it.registeredAtMs > 0) 0 else 1 }, { it.registeredAtMs }, { it.ownerId }))
        .take(50)
        .toList()
}

internal fun exactContactDirectoryMatches(entries: List<NicknameEntity>, query: String): List<NicknameEntity> {
    val nickname = query.trim().removePrefix("@").trim()
    if (nickname.isBlank()) return emptyList()
    return entries.filter {
        NodeIds.isNodeId(it.ownerId) && if (ProfileCallsign.isFullCodeQuery(query)) ProfileCallsign.matches(it.ownerId, query)
        else it.name.equals(nickname, ignoreCase = true)
    }
}
