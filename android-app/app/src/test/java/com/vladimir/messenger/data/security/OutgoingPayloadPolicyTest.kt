package com.vladimir.messenger.data.security

import com.vladimir.messenger.data.call.CallWire
import com.vladimir.messenger.data.contactreset.ContactResetWire
import com.vladimir.messenger.data.file.FileTransferWire
import com.vladimir.messenger.data.file.FileUdpWire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingPayloadPolicyTest {
    private val peer = "pk_${"a".repeat(64)}"
    private val envelope = SealedWire.encode(ByteArray(48) { 1 }, ByteArray(12) { 2 }, ByteArray(32) { 3 })

    @Test
    fun `private text is never forwarded when peer binding or local key is unavailable`() {
        assertNull(OutgoingPayloadPolicy.prepare(peer, "Привет", seal = { null }))
        assertNull(OutgoingPayloadPolicy.prepare(peer, "Привет", seal = { "Привет" }))
        assertEquals(envelope, OutgoingPayloadPolicy.prepare(peer, "Привет", seal = { envelope }))
        assertNull(OutgoingPayloadPolicy.prepare("grp_other", "Привет", seal = { envelope }))
    }

    @Test
    fun `first message after adding a contact cannot leak before HELLO`() {
        var called = false
        assertNull(OutgoingPayloadPolicy.prepare(peer, "first private message") {
            called = true
            null // peer has not sent a signed HELLO yet
        })
        assertTrue(called)
    }

    @Test
    fun `only valid public bootstrap and discovery bypass sealing`() {
        val hello = FileTransferWire.encodeHelloBinding(ByteArray(96) { 7 })
        val reset = ContactResetWire.build(ContactResetWire.EPOCH, peer, "Телефон", ByteArray(64) { 1 }, ByteArray(96) { 2 })
        val udp = FileUdpWire.buildUdpSignal(
            FileUdpWire.KIND_UFSEEK, ByteArray(96) { 7 },
            listOf("192.0.2.1" to 4242), ByteArray(FileUdpWire.SESSION_TAG_BYTES) { 1 },
        )
        val dvaBind = DeviceProfileAnchor.Wire.createBind(peer, "a1b2c3d4e5f60718", 1_762_000_000_000L)!!
        val dvaReplace = DeviceProfileAnchor.Wire.createReplace(
            oldOwnerId = "pk_${"b".repeat(64)}",
            newOwnerId = peer,
            nickname = "vladimir",
            displayName = "Владимир",
            androidId = "a1b2c3d4e5f60718",
            timestampMs = 1_762_000_001_000L,
        )!!
        for (signal in listOf(hello, reset, "APULAN1|req", "APULAN1|offer|192.0.2.1|1234", udp, dvaReplace)) {
            assertTrue(OutgoingPayloadPolicy.isPublicControl(signal))
            assertEquals(signal, OutgoingPayloadPolicy.prepare(peer, signal) { error("must not seal bootstrap") })
        }
        assertFalse("a self-signed TOFU bind must not travel unauthenticated", OutgoingPayloadPolicy.isPublicControl(dvaBind))
        assertEquals(envelope, OutgoingPayloadPolicy.prepare(peer, dvaBind) { envelope })
        assertNull(OutgoingPayloadPolicy.prepare(peer, dvaBind) { null })
        for (private in listOf("Привет", "apu-file1|encoded", "ack|known-id", "APUEDIT1|target|replacement", "APUDEL1|target", "APUGRP1|post|body", "APUGRP1|dir1|broken", "APUGRP1|dva1|bn|forged", "apu-file-hello1|!!!", "APULAN1|private", "APUUDP1|private")) {
            assertFalse(OutgoingPayloadPolicy.isPublicControl(private))
            assertNull(OutgoingPayloadPolicy.prepare(peer, private) { null })
        }
        assertFalse(OutgoingPayloadPolicy.isPublicControl("APULAN1|req|" + "x".repeat(300)))
    }

    @Test
    fun `unsealed fallback admits only strictly parsed encrypted call media not signaling`() {
        val callId = "0123456789abcdef0123456789abcdef"
        val encryptedFrame = CallWire.buildAudio(callId, 1, 10, ByteArray(32) { 7 })
        val batch = CallWire.buildAudioBatch(
            callId,
            listOf(CallWire.Packet.Audio(callId, 1, 10, ByteArray(32) { 7 })),
        )
        assertTrue(OutgoingPayloadPolicy.allowsUnsealedTransport(encryptedFrame))
        assertTrue(OutgoingPayloadPolicy.allowsUnsealedTransport(batch))
        assertFalse(OutgoingPayloadPolicy.allowsUnsealedTransport(CallWire.buildRing(callId)))
        assertFalse(OutgoingPayloadPolicy.allowsUnsealedTransport("APUCALL1|ab|broken"))
        // Generic private send still seals media frames; only its dedicated transport
        // fallback is allowed to carry the already-AEAD-protected frame in clear.
        assertEquals(envelope, OutgoingPayloadPolicy.prepare(peer, encryptedFrame) { envelope })
    }

    @Test
    fun `malformed sealed prefix is not sent as an envelope`() {
        assertEquals(envelope, OutgoingPayloadPolicy.prepare(peer, envelope) { error("already sealed") })
        assertNull(OutgoingPayloadPolicy.prepare(peer, "APUSEAL1|not-an-envelope") {
            error("do not wrap an invalid sealed prefix")
        })
    }
}
