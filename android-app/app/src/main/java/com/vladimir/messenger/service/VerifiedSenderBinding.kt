package com.vladimir.messenger.service

import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.pairing.DevicePairingWire
import com.vladimir.messenger.data.security.MessageSealer
import com.vladimir.messenger.data.security.OutgoingPayloadPolicy
import com.vladimir.messenger.data.security.SealedWire

/**
 * A transport sender field is only a claim. Protected control handlers may use
 * it only when a sealed envelope was successfully opened and its signed binding
 * names that same expected sender.
 */
internal fun hasVerifiedSenderBinding(
    sealed: Boolean,
    openedByExpectedSender: Boolean,
): Boolean = sealed && openedByExpectedSender

internal fun isVerifiedSender(sealed: Boolean, rawText: String, senderId: String): Boolean =
    hasVerifiedSenderBinding(sealed, MessageSealer.openedByExpectedSender(rawText, senderId))

internal fun shouldDropRawIngress(sealed: Boolean, rawText: String, senderId: String): Boolean {
    if (sealed) return false
    val allowed = DevicePairingWire.isPairingText(rawText) ||
        runCatching { OutgoingPayloadPolicy.allowsUnsealedTransport(rawText) }.getOrDefault(false)
    if (!allowed) Log.w("CoreServerService", "unauthenticated unsealed message/control dropped sender=$senderId")
    return !allowed
}

internal data class VerifiedTransportContent(val content: String, val authenticated: Boolean)

/** Opens relay content once, then verifies either its sender binding or public-control allowlist. */
internal fun verifyRelayContent(
    context: Context,
    senderId: String,
    rawText: String,
): VerifiedTransportContent? {
    val sealed = SealedWire.isSealed(rawText)
    val content = if (sealed) MessageSealer.open(context, rawText) ?: return null else rawText
    val authenticated = isVerifiedSender(sealed, rawText, senderId)
    val allowedPublicControl = runCatching { OutgoingPayloadPolicy.allowsUnsealedTransport(content) }
        .getOrDefault(false)
    if (!authenticated && !allowedPublicControl) return null
    return VerifiedTransportContent(content, authenticated)
}

internal fun shouldDropRelayContent(text: String, authenticated: Boolean): Boolean =
    !authenticated && !runCatching { OutgoingPayloadPolicy.allowsUnsealedTransport(text) }
        .getOrDefault(false)

internal fun rejectUnauthenticatedDeliveryAck(authenticated: Boolean, senderId: String, source: String): Boolean {
    if (authenticated) return false
    Log.w("CoreServerService", "unauthenticated delivery ACK from $source dropped sender=$senderId")
    return true
}

internal fun rejectUnverifiedMirrorEnvelope(senderId: String, authenticated: Boolean): Boolean {
    if (authenticated) return false
    Log.w("CoreServerService", "unpaired mirror envelope ignored sender=$senderId")
    return true
}
