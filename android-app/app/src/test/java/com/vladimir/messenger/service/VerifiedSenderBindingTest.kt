package com.vladimir.messenger.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedSenderBindingTest {
    @Test
    fun selfAssertedOrMismatchedTransportSenderCannotAuthorizeProtectedControls() {
        assertFalse(hasVerifiedSenderBinding(sealed = false, openedByExpectedSender = false))
        assertFalse(hasVerifiedSenderBinding(sealed = false, openedByExpectedSender = true))
        assertFalse(hasVerifiedSenderBinding(sealed = true, openedByExpectedSender = false))
        assertTrue(hasVerifiedSenderBinding(sealed = true, openedByExpectedSender = true))
    }
}
