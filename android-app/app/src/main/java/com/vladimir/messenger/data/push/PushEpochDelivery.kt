package com.vladimir.messenger.data.push

import java.util.concurrent.CancellationException
import java.util.logging.Logger
import uniffi.p2p_core.fileExchangeBindingNodeId

/**
 * Delivers this device's own epoch to a peer: an `offer` of the newly registered
 * epoch, or a `revoke` of the old one.
 *
 * Why it is needed at all: a mailbox is addressed by the *receiver's* epoch,
 * which the receiver offered to the sender. Until our own offer reaches the
 * peer, the peer cannot write into this device's mailbox and no push can ever
 * arrive. The peer's epoch is used only as the destination address; the
 * envelope content remains our own announcement.
 *
 * What this class does NOT do: it does not prove delivery. A queued outbox entry
 * is durable, and `HANDLED` from the server is a server-side statement; neither
 * means the peer opened it. The entry is retired only after the server accepted
 * it, and a repeated attempt reuses the exact same id and ciphertext.
 *
 * Trust: every attempt re-reads the live pin, the local binding and the secret,
 * and re-derives the route from them. A changed pin, a changed local identity or
 * an unreadable journal stops the attempt instead of sending to a stale peer.
 */
internal class PushEpochDelivery(
    private val outbox: PushEpochOutbox,
    private val client: PushMailboxHttpClient,
    private val crypto: PushWakeCrypto,
    private val recordFailure: () -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val bindingNodeId: (ByteArray) -> String = ::fileExchangeBindingNodeId,
) {
    sealed interface Outcome {
        /** The server accepted the sealed announcement; still not delivery. */
        object Handled : Outcome
        /** The server stored it and a wake is queued for the peer. */
        object Stored : Outcome
        /** Nothing was sent: no pin, no epoch, a changed identity or unusable state. */
        object NotReady : Outcome
        /** The peer has no usable epoch, so its mailbox cannot be addressed yet. */
        object NoPeerEpoch : Outcome
        /** A durable outbox entry exists and a later attempt will reuse it. */
        object Deferred : Outcome
        object Throttled : Outcome
        object Failed : Outcome
    }

    /**
     * Offers [state]'s epoch to [peerId], sealing it under the peer's pinned
     * binding. Only the sender direction can produce an offer, and only a live
     * registration with an accepted epoch can be offered at all.
     */
    suspend fun offer(
        state: PushRegistrationState.State,
        peerEpoch: PushEpochProtocol.State?,
        peerId: String,
        localBinding: ByteArray,
        pinnedPeer: ByteArray,
        localSecret: ByteArray,
    ): Outcome = send(state, peerEpoch, peerId, localBinding, pinnedPeer, localSecret)

    /** Sends the revocation of an epoch the peer must stop using. */
    suspend fun revoke(
        state: PushRegistrationState.State,
        peerEpoch: PushEpochProtocol.State?,
        peerId: String,
        localBinding: ByteArray,
        pinnedPeer: ByteArray,
        localSecret: ByteArray,
    ): Outcome {
        if (state.phase != PushRegistrationState.Phase.REVOKING &&
            state.phase != PushRegistrationState.Phase.REVOKED
        ) return Outcome.NotReady
        return send(state, peerEpoch, peerId, localBinding, pinnedPeer, localSecret)
    }

    private suspend fun send(
        state: PushRegistrationState.State,
        peerEpoch: PushEpochProtocol.State?,
        peerId: String,
        localBinding: ByteArray,
        pinnedPeer: ByteArray,
        localSecret: ByteArray,
    ): Outcome {
        if (localBinding.size !in 1..512 || pinnedPeer.size !in 1..512 || localSecret.size != 32) {
            return Outcome.NotReady
        }
        val announcement = state.announcement() ?: return Outcome.NotReady
        // The mailbox belongs to the receiver. Its address is derived from the
        // epoch the receiver offered us, not from our own announcement. Passing
        // our own state here made every mailbox offer fail closed and silently
        // fall back to the ordinary transport.
        val peerEpochHex = peerEpoch
            ?.takeIf { it.action == PushEpochProtocol.Action.OFFER }?.epochHex
            ?: return Outcome.NoPeerEpoch
        val local = localBinding.copyOf()
        val peer = pinnedPeer.copyOf()
        val secret = localSecret.copyOf()
        return try {
            val localId = runCatching { bindingNodeId(local) }.getOrNull()
                ?: return Outcome.NotReady
            val peerNodeId = runCatching { bindingNodeId(peer) }.getOrNull()
                ?: return Outcome.NotReady
            if (peerNodeId != peerId || localId == peerNodeId) return Outcome.NotReady
            val packet = PushEpochProtocol.parse(announcement) ?: return Outcome.NotReady
            // The offered epoch must belong to this exact pair.
            if (packet.ownerBindingHash != PushEpochProtocol.bindingHash(local) ||
                packet.targetBindingHash != PushEpochProtocol.bindingHash(peer)
            ) return Outcome.NotReady
            if (peerEpoch.ownerBindingHash != PushEpochProtocol.bindingHash(peer) ||
                peerEpoch.targetBindingHash != PushEpochProtocol.bindingHash(local)
            ) return Outcome.NoPeerEpoch

            val now = nowMs()
            val expiresAt = now + ttlMs
            if (!PushMailboxProtocol.validTimestamp(now)) return Outcome.NotReady
            val draft = PushMailboxOutbox.Draft(
                id = recordId(localId, peerNodeId, peerEpoch, state.generation, announcement),
                sender = localId,
                recipient = peerNodeId,
                sentAtMs = now,
                content = announcement,
                localBinding = local,
                pinnedPeer = peer,
                localSecret = secret,
                epoch = peerEpoch,
                expiresAt = expiresAt,
            )
            val prepared = when (val result = outbox.prepare(draft) { true }) {
                is PushMailboxOutbox.Result.Ready -> result
                PushMailboxOutbox.Result.Unavailable -> return Outcome.Deferred
                else -> return Outcome.NotReady
            }
            val material = crypto.derive(local, peer, secret, peerEpochHex, true)
                ?: return Outcome.NotReady
            val request = try {
                material.mailboxPut(
                    localBinding = local,
                    pinnedPeerBinding = peer,
                    state = peerEpoch,
                    id = prepared.entry.id,
                    expiresAt = prepared.entry.expiresAt,
                    envelope = prepared.entry.envelope,
                    current = { true },
                )
            } finally {
                material.close()
            } ?: return Outcome.NotReady

            return when (val result = client.put(request)) {
                is PushMailboxHttpClient.PutResult.Handled -> {
                    outbox.retire(prepared.entry) { true }
                    Outcome.Handled
                }
                is PushMailboxHttpClient.PutResult.Stored -> {
                    // The entry stays: the peer may still need it after a restart,
                    // and re-sending the same id is idempotent on the server.
                    Outcome.Stored
                }
                PushMailboxHttpClient.PutResult.RouteUnavailable,
                PushMailboxHttpClient.PutResult.Conflict -> Outcome.Failed
                PushMailboxHttpClient.PutResult.Throttled -> Outcome.Throttled
                PushMailboxHttpClient.PutResult.Rejected -> Outcome.NotReady
                PushMailboxHttpClient.PutResult.Unavailable -> Outcome.Deferred
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            diag()
            Outcome.Failed
        } finally {
            java.util.Arrays.fill(local, 0)
            java.util.Arrays.fill(peer, 0)
            java.util.Arrays.fill(secret, 0)
        }
    }

    /**
     * A stable id per (device, generation, announcement): a retried send reuses
     * the same server row instead of creating a second message for the peer.
     */
    private fun recordId(
        localId: String,
        peerId: String,
        peerEpoch: PushEpochProtocol.State,
        generation: Long,
        announcement: String,
    ): String =
        java.util.UUID.nameUUIDFromBytes(
            (
                "apu-push-epoch:$localId:$peerId:${peerEpoch.generation}:"
                    + "${peerEpoch.epochHex}:$generation:$announcement"
                ).toByteArray(Charsets.UTF_8),
        ).toString()

    private fun diag() {
        try {
            recordFailure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Logger.getLogger("PushEpochDelivery").warning("Epoch delivery diagnostics unavailable")
        }
    }

    companion object {
        /**
         * The peer may be offline for a weekend; the outbox keeps the exact
         * ciphertext and the Worker accepts a cutoff up to seven days ahead.
         */
        const val DEFAULT_TTL_MS: Long = 7L * 24 * 60 * 60 * 1000
    }
}
