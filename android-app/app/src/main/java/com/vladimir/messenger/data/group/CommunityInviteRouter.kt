package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.data.repository.ContactRepository
import com.vladimir.messenger.service.IncomingAckDeduplicator
import com.vladimir.messenger.util.AppShare
import com.vladimir.messenger.util.GroupInviteRef
import com.vladimir.messenger.util.NodeIds
import javax.inject.Inject
import javax.inject.Singleton

/** Routes encrypted direct invite controls to the local Communities inbox. */
@Singleton
class CommunityInviteRouter @Inject constructor(
    private val chats: ChatRepository,
    private val contacts: ContactRepository,
    private val inbox: GroupInviteInboxStore,
) {
    suspend fun handle(senderId: String, text: String, onBlocked: suspend (String, String) -> Unit): Boolean {
        val clean = com.vladimir.messenger.data.textcolor.TextColorWire.decode(text)?.text ?: text
        if (!GroupInviteRequestWire.isPacket(clean)) return false
        val request = GroupInviteRequestWire.parse(clean) ?: return true
        val cardText = AppShare.groupsInviteText(request.invites.map {
            GroupInviteRef(it.title, it.link, it.isChannel)
        })
        if (chats.isInviteBlocked(senderId, cardText)) {
            runCatching { onBlocked(senderId, cardText) }
                .onFailure { Log.w(TAG, "Blocked-invite notice failed: ${it.message}") }
            return true
        }
        val name = contacts.getContactById(senderId)?.displayName ?: NodeIds.autoName(senderId)
        inbox.receive(senderId, name, request)
        return true
    }

    /** Main ingress variant owns the ACK; write failures stay unacknowledged for retry. */
    suspend fun handleAndAck(
        senderId: String,
        text: String,
        messageId: String,
        rawText: String,
        onBlocked: suspend (String, String) -> Unit,
    ): Boolean {
        val clean = com.vladimir.messenger.data.textcolor.TextColorWire.decode(text)?.text ?: text
        if (!GroupInviteRequestWire.isPacket(clean)) return false
        val handled = runCatching { handle(senderId, clean, onBlocked) }
            .onFailure { Log.w(TAG, "Community invite inbox write failed; leave unacknowledged") }
            .getOrDefault(false)
        if (handled) runCatching { IncomingAckDeduplicator.sendDeliveryAck(messageId, senderId, rawText) }
            .onFailure { Log.w(TAG, "Community invite ACK failed") }
        return true
    }

    private companion object { const val TAG = "CommunityInviteRouter" }
}
