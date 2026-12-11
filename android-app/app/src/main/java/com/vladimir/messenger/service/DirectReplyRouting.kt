package com.vladimir.messenger.service

import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.chatclear.ChatClearRegistry
import com.vladimir.messenger.data.file.FileExchangePeerStore
import com.vladimir.messenger.data.mirror.MirrorChannel
import com.vladimir.messenger.data.local.AppDatabase
import com.vladimir.messenger.data.receipt.applyPeerScopedDeliveryAck
import com.vladimir.messenger.data.reply.DirectReplyIngress
import com.vladimir.messenger.data.reply.DirectReplyPinnedApply
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.data.security.SealedWire

/** Production callbacks for the same receive policy on direct, CF and paired routes. */
internal fun directReplyIngress(
    context: Context,
    repository: ChatRepository,
    database: AppDatabase,
    pins: FileExchangePeerStore,
    mirror: () -> MirrorChannel?,
): DirectReplyIngress {
    val pinnedApply = DirectReplyPinnedApply(
        bindingFromWire = SealedWire::senderBinding,
        withPin = { sender, action -> pins.withPinnedBinding(sender, action) },
        apply = { sender, packet ->
            val applied = repository.applyDirectReply(sender, packet)
            if (applied) {
                try {
                    // A verified, stored quote is evidence only for its exact
                    // outgoing target. It is not an explicit read receipt.
                    applyPeerScopedDeliveryAck(database, packet.replyToId, sender, repository::markOutgoingMessageDelivered)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("DirectReplyIngress", "reply delivery reconciliation failed: ${error.javaClass.simpleName}")
                }
            }
            applied
        },
    )
    return DirectReplyIngress(
        isCleared = { sender, parent -> ChatClearRegistry.isCleared(context, sender, parent) },
        apply = repository::applyDirectReply,
        applyNetwork = pinnedApply::apply,
        forwardVerified = { sender, chat, id, text ->
            mirror()?.publishEnvelope(sender, chat, id, text, replySourceAuthenticated = true)
        },
        acknowledge = { id, sender -> RustBridge.sendDeliveryAck(id, sender); Unit },
        recordFailure = { stage, error -> Log.w("DirectReplyIngress", "$stage failed: ${error.javaClass.simpleName}") },
    )
}
