package com.vladimir.messenger.data.diagnostics

import com.vladimir.messenger.util.ProfileCallsign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Ярлык владельца в отчёте «Логи»: отчёт с пяти телефонов должен сразу
 * говорить, чей это лог (владелец 2026-12-18: «server7», «server67», «server3»).
 * Ник стоит первым — по нему телефоны различают.
 */
class OwnerIdentityTest {

    private val node = "pk_" + "ab".repeat(16)

    @Test
    fun nicknameGoesFirstThenNameThenCallsign() {
        val expected = "@server3 · Анна Жемчугова · позывной ${ProfileCallsign.withPrefix(node)}"
        assertEquals(expected, OwnerIdentity.compose("Анна Жемчугова", "server3", node))
    }

    @Test
    fun usernameKeepsSingleAt() {
        assertEquals(
            "@server7",
            OwnerIdentity.compose("server7", "@server7", nodeId = null),
        )
    }

    @Test
    fun sameNameAndNickAreNotDuplicated() {
        assertEquals("@server7", OwnerIdentity.compose("server7", "server7", null))
    }

    @Test
    fun callsignSurvivesNicknameChange() {
        val before = OwnerIdentity.compose("Анна Жемчугова", "server7", node)
        val after = OwnerIdentity.compose("Анна Жемчугова", "server67", node)
        val callsign = ProfileCallsign.withPrefix(node)
        assertEquals(callsign, before?.substringAfter("позывной "))
        assertEquals(callsign, after?.substringAfter("позывной "))
    }

    @Test
    fun emptyProfileHasNoLabel() {
        assertNull(OwnerIdentity.compose(null, null, null))
        assertNull(OwnerIdentity.compose("  ", "  ", "  "))
    }

    @Test
    fun nodeWithoutCallsignStillShowsNickAndName() {
        assertEquals("@server3 · Анна Жемчугова", OwnerIdentity.compose("Анна Жемчугова", "server3", "не узел"))
        assertEquals("server7", OwnerIdentity.compose("server7", null, "не узел"))
    }
}
