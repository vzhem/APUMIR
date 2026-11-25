package com.vladimir.messenger.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingAckDeduplicatorTest {

    @Test
    fun `only identical previously acknowledged wire is suppressed`() {
        val sender = "pk_sender"
        val id = "message-1"
        val wire = "APUSEAL1|ciphertext-a"

        assertNull(IncomingAckDeduplicator.previouslyAcknowledged(sender, id, wire))
        IncomingAckDeduplicator.recordAcknowledged(sender, id, wire, roomCommitted = true)

        assertEquals(true, IncomingAckDeduplicator.previouslyAcknowledged(sender, id, wire))
        assertNull(IncomingAckDeduplicator.previouslyAcknowledged(sender, id, "APUSEAL1|ciphertext-b"))
        assertNull(IncomingAckDeduplicator.previouslyAcknowledged("pk_other", id, wire))
    }

    @Test
    fun `ack command refusal does not seed cache`() {
        IncomingAckDeduplicator.recordIfAckAccepted(
            "pk_sender", "message-2", "wire", roomCommitted = false, accepted = false,
        )
        assertNull(IncomingAckDeduplicator.previouslyAcknowledged("pk_sender", "message-2", "wire"))

        IncomingAckDeduplicator.recordIfAckAccepted(
            "pk_sender", "message-2", "wire", roomCommitted = false, accepted = true,
        )
        assertEquals(false, IncomingAckDeduplicator.previouslyAcknowledged("pk_sender", "message-2", "wire"))
    }
}
