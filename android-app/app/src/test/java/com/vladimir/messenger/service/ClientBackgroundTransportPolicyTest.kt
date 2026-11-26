package com.vladimir.messenger.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientBackgroundTransportPolicyTest {
    @Test
    fun `ordinary client sleeps only when a tested push path is available`() {
        assertTrue(ClientBackgroundTransportPolicy.shouldStopCore(
            serverMode = false, appForeground = false, callActive = false, pushReceiveAvailable = true,
        ))
        assertFalse(ClientBackgroundTransportPolicy.shouldStopCore(
            serverMode = false, appForeground = false, callActive = false, pushReceiveAvailable = false,
        ))
    }

    @Test
    fun `ordinary client stays connected while its UI is active`() {
        assertFalse(ClientBackgroundTransportPolicy.shouldStopCore(serverMode = false, appForeground = true, callActive = false, pushReceiveAvailable = true))
    }

    @Test
    fun `live calls keep the transport even in ordinary mode`() {
        assertFalse(ClientBackgroundTransportPolicy.shouldStopCore(serverMode = false, appForeground = false, callActive = true, pushReceiveAvailable = true))
    }

    @Test
    fun `server mode remains online in the background`() {
        assertFalse(ClientBackgroundTransportPolicy.shouldStopCore(serverMode = true, appForeground = false, callActive = false, pushReceiveAvailable = true))
    }
}
