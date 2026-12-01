package com.vladimir.messenger.ui.screens.contacts

import com.vladimir.messenger.data.local.entity.NicknameEntity
import com.vladimir.messenger.util.ProfileCallsign
import org.junit.Assert.*
import org.junit.Test

class ContactDirectorySearchTest {
    private val alice = NicknameEntity("pk_" + "1a".repeat(32), "Алиса", 1)
    private val bob = NicknameEntity("pk_" + "2b".repeat(32), "Bob_12", 2)
    private val entries = listOf(alice, bob)

    @Test fun searchesNicknameIgnoringAtSignAndCaseIncludingCyrillic() {
        assertEquals(listOf(alice), searchContactDirectory(entries, " @АЛИ "))
        assertEquals(listOf(bob), searchContactDirectory(entries, "bob_"))
        assertEquals(listOf(alice), exactContactDirectoryMatches(entries, "@АЛИСА"))
        assertTrue(searchContactDirectory(entries, "@").isEmpty())
    }

    @Test fun searchesCodeWithSupportedFormatsAndPrefix() {
        val code = ProfileCallsign.of(alice.ownerId)!!
        assertTrue(searchContactDirectory(entries, code).contains(alice))
        assertTrue(searchContactDirectory(entries, "APU-$code").contains(alice))
        assertTrue(searchContactDirectory(entries, code.replace("-", "")).contains(alice))
        assertTrue(searchContactDirectory(entries, code.take(3)).contains(alice))
        assertEquals(listOf(alice), exactContactDirectoryMatches(entries, code))
    }

    @Test fun exactMatchesPreserveAmbiguityAndResultsAreBounded() {
        val copy = bob.copy(ownerId = "pk_" + "3c".repeat(32), name = "BOB_12")
        assertEquals(2, exactContactDirectoryMatches(entries + copy, "@bob_12").size)
        val many = (1..60).map { bob.copy(ownerId = "pk_" + it.toString(16).padStart(32, '0')) }
        assertEquals(50, searchContactDirectory(many, "bob").size)
    }
    @Test fun incompleteLegacyAddressIsNotAnAddableSearchResult() {
        val old = alice.copy(ownerId = alice.ownerId.take(16) + "...")
        assertEquals(listOf(alice), searchContactDirectory(listOf(old, alice), "али"))
        assertTrue(searchContactDirectory(listOf(old), "али").isEmpty())
        assertEquals(listOf(alice), exactContactDirectoryMatches(listOf(old, alice), "алиса"))
    }

    @Test fun distinctFullAddressesWithSameNameAreNeverMerged() {
        val other = alice.copy(ownerId = "pk_" + "3c".repeat(32))
        assertEquals(2, searchContactDirectory(listOf(alice, other), "али").size)
        assertEquals(2, exactContactDirectoryMatches(listOf(alice, other), "алиса").size)
    }

}
