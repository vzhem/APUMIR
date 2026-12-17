package com.vladimir.messenger.data.group

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Durable local inbox for incoming group/channel invitations; never a chat message. */
@Singleton
class GroupInviteInboxStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    data class Entry(
        val id: String,
        val senderId: String,
        val requestId: String,
        val senderName: String,
        val groupId: String,
        val title: String,
        val link: String,
        val isChannel: Boolean,
        val receivedAtMs: Long,
        val status: String = PENDING,
    )

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()
    private val mutableEntries = MutableStateFlow(load())
    val entries: StateFlow<List<Entry>> = mutableEntries.asStateFlow()

    fun receivePacket(senderId: String, senderName: String, raw: String): Boolean {
        val clean = com.vladimir.messenger.data.textcolor.TextColorWire.decode(raw)?.text ?: raw
        if (!GroupInviteRequestWire.isPacket(clean)) return false
        GroupInviteRequestWire.parse(clean)?.let { receive(senderId, senderName, it) }
        return true
    }

    /** Store one row per community. Repeated delivery is idempotent. */
    fun receive(senderId: String, senderName: String, request: GroupInviteRequestWire.Request): Int = synchronized(lock) {
        val current = mutableEntries.value.toMutableList()
        val now = System.currentTimeMillis()
        request.invites.forEachIndexed { itemIndex, invite ->
            val target = GroupInviteLinks.parseTarget(invite.link)
            val groupId = target?.groupId.orEmpty()
            val id = if (groupId.isNotBlank()) "$senderId:$groupId" else "$senderId:${request.requestId}:$itemIndex"
            val existingIndex = current.indexOfFirst { it.id == id }
            val previous = current.getOrNull(existingIndex)
            if (previous?.requestId == request.requestId && previous.status != PENDING) return@forEachIndexed
            val entry = Entry(
                id = id,
                senderId = senderId,
                requestId = request.requestId,
                senderName = senderName.take(100),
                groupId = groupId,
                title = invite.title.ifBlank { target?.title.orEmpty() }.take(120),
                link = invite.link,
                isChannel = invite.isChannel,
                receivedAtMs = if (previous?.status == PENDING) previous.receivedAtMs else now,
                status = PENDING,
            )
            if (existingIndex >= 0) current[existingIndex] = entry else current += entry
        }
        val bounded = current.sortedByDescending { it.receivedAtMs }.take(MAX_ENTRIES)
        persist(bounded)
        mutableEntries.value = bounded
        bounded.count { it.status == PENDING }
    }

    fun mark(entryId: String, status: String): Boolean = synchronized(lock) {
        if (status !in setOf(ACCEPTED, REJECTED)) return false
        val updated = mutableEntries.value.map { if (it.id == entryId) it.copy(status = status) else it }
        if (updated == mutableEntries.value) return false
        persist(updated)
        mutableEntries.value = updated
        true
    }

    private fun load(): List<Entry> = runCatching {
        val json = prefs.getString(KEY, null) ?: return emptyList()
        val array = JSONArray(json)
        buildList {
            for (index in 0 until minOf(array.length(), MAX_ENTRIES)) {
                val row = array.optJSONObject(index) ?: continue
                val entry = Entry(
                    id = row.optString("id"), senderId = row.optString("sender"),
                    requestId = row.optString("requestId"), senderName = row.optString("senderName"),
                    groupId = row.optString("group"), title = row.optString("title"),
                    link = row.optString("link"), isChannel = row.optBoolean("channel"),
                    receivedAtMs = row.optLong("receivedAt"), status = row.optString("status", PENDING),
                )
                if (entry.id.isNotBlank() && entry.senderId.isNotBlank() && entry.requestId.isNotBlank() &&
                    entry.link.isNotBlank() && entry.status in setOf(PENDING, ACCEPTED, REJECTED)
                ) add(entry)
            }
        }
    }.getOrDefault(emptyList())

    private fun persist(entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject()
                .put("id", entry.id).put("sender", entry.senderId).put("requestId", entry.requestId)
                .put("senderName", entry.senderName).put("group", entry.groupId).put("title", entry.title)
                .put("link", entry.link).put("channel", entry.isChannel)
                .put("receivedAt", entry.receivedAtMs).put("status", entry.status))
        }
        check(prefs.edit().putString(KEY, array.toString()).commit()) { "Could not persist community invitation" }
    }

    companion object {
        const val PENDING = "PENDING"
        const val ACCEPTED = "ACCEPTED"
        const val REJECTED = "REJECTED"
        private const val PREFS = "community_invite_inbox_v1"
        private const val KEY = "entries"
        private const val MAX_ENTRIES = 500
    }
}
