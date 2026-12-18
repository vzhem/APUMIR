package com.vladimir.messenger.data.diagnostics

import com.vladimir.messenger.util.ProfileCallsign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Ярлык владельца в отчёте «Логи»: отчёт с пяти телефонов должен сразу
 * говорить, чей это лог (владелец 2026-12-18: «server7», «server67»).
 */
class OwnerIdentityTest {

    private val node = "pk_" + "ab".repeat(16)

    @Test
    fun labelContainsNameUsernameAndCallsign() {
        val expected = "server7 (@server7) · позывной ${ProfileCallsign.withPrefix(node)}"
        assertEquals(expected, OwnerIdentity.compose("server7", "server7", node))
    }

    @Test
    fun usernameKeepsSingleAt() {
        assertEquals(
            "server7 (@server7)",
            OwnerIdentity.compose("server7", "@server7", node = null),
        )
    }

    @Test
    fun callsignSurvivesNicknameChange() {
        val withName = OwnerIdentity.compose("server7", "server7", node)
        val renamed = OwnerIdentity.compose("server67", "server67", node)
        val callsign = ProfileCallsign.withPrefix(node)
        assertEquals(callsign, withName?.substringAfter("позывной "))
        assertEquals(callsign, renamed?.substringAfter("позывной "))
    }

    @Test
    fun emptyProfileHasNoLabel() {
        assertNull(OwnerIdentity.compose(null, null, null))
        assertNull(OwnerIdentity.compose("  ", "  ", "  "))
    }

    @Test
    fun nodeWithoutCallsignStillShowsName() {
        assertEquals("server7", OwnerIdentity.compose("server7", null, "не узел"))
    }
}
