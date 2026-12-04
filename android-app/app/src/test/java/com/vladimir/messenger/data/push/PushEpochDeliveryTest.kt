package com.vladimir.messenger.data.push

import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mailbox belongs to the receiver, so its address must come from the
 * receiver's epoch. These tests pin that direction and the reinstall cases:
 * a new local epoch, a rotated peer epoch and a weekend-long offline cutoff.
 */
class PushEpochDeliveryTest {
    private val local = byteArrayOf(1, 2, 3)
    private val peer = byteArrayOf(4, 5, 6)
    private val secret = ByteArray(32) { 7 }
    private val localId = "pk_" + "1".repeat(32)
    private val peerId = "pk_" + "2".repeat(32)
    private val ownEpoch = "0a".repeat(16)
    private val peerEpochHex = "0b".repeat(16)
    private val now = 1_700_000_000_000L

    private class FakeOutbox : PushEpochOutbox {
        val drafts = ArrayList<PushMailboxOutbox.Draft>()
        var result: PushMailboxOutbox.Result = PushMailboxOutbox.Result.Unavailable
        override fun prepare(
            draft: PushMailboxOutbox.Draft,
            current: () -> Boolean,
        ): PushMailboxOutbox.Result {
            drafts += draft
            return result
        }
        override fun retire(
            entry: PushMailboxOutbox.Entry,
            current: () -> Boolean,
        ): PushMailboxOutbox.RetireResult = PushMailboxOutbox.RetireResult.RETIRED
    }

    private fun ownState(generation: Long = 1): PushRegistrationState.State {
        val fresh = PushRegistrationState.fresh(
            PushEpochProtocol.bindingHash(local),
            PushEpochProtocol.bindingHash(peer),
            generation,
            ownEpoch,
            "0c".repeat(16),
        )!!
        val reserved = fresh.reserve()!!
        return reserved.registered(reserved.sequence, "ab".repeat(32), now)!!
    }

    private fun peerEpoch(
        generation: Long = 5,
        epoch: String = peerEpochHex,
    ): PushEpochProtocol.State {
        val text = PushEpochProtocol.encodeOffer(
            generation,
            PushEpochProtocol.bindingHash(peer),
            PushEpochProtocol.bindingHash(local),
            epoch,
        )!!
        return PushEpochProtocol.State.from(PushEpochProtocol.parse(text)!!)
    }

    private fun revokedPeerEpoch(): PushEpochProtocol.State {
        val text = PushEpochProtocol.encodeRevoke(
            6,
            PushEpochProtocol.bindingHash(peer),
            PushEpochProtocol.bindingHash(local),
        )!!
        return PushEpochProtocol.State.from(PushEpochProtocol.parse(text)!!)
    }

    private fun delivery(outbox: PushEpochOutbox): PushEpochDelivery {
        val endpoint = PushEndpoint.approved("https://push.example", setOf("push.example"))!!
        return PushEpochDelivery(
            outbox = outbox,
            client = PushMailboxHttpClient(
                endpoint,
                PushMailboxPost { _, _, _ -> error("network must not be reached") },
                { },
            ),
            crypto = PushWakeCrypto(
                derive = { _, _, _, _, _ -> error("derivation must not be reached") },
                sign = { _, _, _, _, _, _, _ -> error("not used") },
                signMailbox = { _, _, _, _, _, _, _ -> error("not used") },
                recordFailure = { },
            ),
            nowMs = { now },
            bindingNodeId = { binding ->
                when {
                    binding.contentEquals(local) -> localId
                    binding.contentEquals(peer) -> peerId
                    else -> error("unknown binding")
                }
            },
        )
    }

    @Test fun offerUsesThePeerEpochAsTheMailboxAddress() = runBlocking {
        val outbox = FakeOutbox()
        val own = ownState()
        val destination = peerEpoch()
        assertEquals(
            PushEpochDelivery.Outcome.Deferred,
            delivery(outbox).offer(own, destination, peerId, local, peer, secret),
        )
        val draft = outbox.drafts.single()
        assertEquals(destination, draft.epoch)
        assertEquals(own.announcement(), draft.content)
        assertEquals(localId, draft.sender)
        assertEquals(peerId, draft.recipient)
        // A weekend offline is inside the Worker's seven-day mailbox cutoff.
        assertEquals(PushEpochDelivery.DEFAULT_TTL_MS, draft.expiresAt - now)
        assertEquals(7L * 24 * 60 * 60 * 1000, PushEpochDelivery.DEFAULT_TTL_MS)
    }

    @Test fun aMissingOrRevokedPeerEpochNeverTouchesTheOutbox() = runBlocking {
        val outbox = FakeOutbox()
        val delivery = delivery(outbox)
        assertEquals(
            PushEpochDelivery.Outcome.NoPeerEpoch,
            delivery.offer(ownState(), null, peerId, local, peer, secret),
        )
        assertEquals(
            PushEpochDelivery.Outcome.NoPeerEpoch,
            delivery.offer(ownState(), revokedPeerEpoch(), peerId, local, peer, secret),
        )
        assertTrue(outbox.drafts.isEmpty())
    }

    @Test fun aPeerEpochRotationGetsADifferentStableId() = runBlocking {
        val outbox = FakeOutbox()
        val delivery = delivery(outbox)
        val own = ownState()
        val first = peerEpoch(generation = 5, epoch = "0b".repeat(16))
        val same = peerEpoch(generation = 5, epoch = "0b".repeat(16))
        val rotated = peerEpoch(generation = 6, epoch = "0d".repeat(16))
        delivery.offer(own, first, peerId, local, peer, secret)
        delivery.offer(own, same, peerId, local, peer, secret)
        delivery.offer(own, rotated, peerId, local, peer, secret)
        assertEquals(3, outbox.drafts.size)
        assertEquals(outbox.drafts[0].id, outbox.drafts[1].id)
        assertTrue(outbox.drafts[0].id != outbox.drafts[2].id)
    }

    @Test fun wrongPeerEpochBindingsAreRejectedBeforeTheOutbox() = runBlocking {
        val outbox = FakeOutbox()
        val wrong = PushEpochProtocol.State.from(
            PushEpochProtocol.parse(
                PushEpochProtocol.encodeOffer(
                    5,
                    PushEpochProtocol.bindingHash(byteArrayOf(9)),
                    PushEpochProtocol.bindingHash(local),
                    peerEpochHex,
                )!!,
            )!!,
        )
        assertEquals(
            PushEpochDelivery.Outcome.NoPeerEpoch,
            delivery(outbox).offer(ownState(), wrong, peerId, local, peer, secret),
        )
        assertTrue(outbox.drafts.isEmpty())
    }

    @Test fun cancellationIsNotConvertedIntoAnOutcome() = runBlocking {
        val outbox = object : PushEpochOutbox {
            override fun prepare(
                draft: PushMailboxOutbox.Draft,
                current: () -> Boolean,
            ): PushMailboxOutbox.Result = throw CancellationException("stop")
            override fun retire(
                entry: PushMailboxOutbox.Entry,
                current: () -> Boolean,
            ): PushMailboxOutbox.RetireResult = PushMailboxOutbox.RetireResult.RETIRED
        }
        val result = runCatching {
            delivery(outbox).offer(ownState(), peerEpoch(), peerId, local, peer, secret)
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertNull(result.getOrNull())
    }
}
