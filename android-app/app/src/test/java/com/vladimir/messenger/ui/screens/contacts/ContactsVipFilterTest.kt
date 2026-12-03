package com.vladimir.messenger.ui.screens.contacts

import com.vladimir.messenger.domain.model.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsVipFilterTest {
    private val aliceId = "pk_" + "1a".repeat(32)
    private val bobId = "pk_" + "2b".repeat(32)
    private val rows = buildContactChatRows(listOf(
        Contact(aliceId.uppercase(), "Алиса", username = "alice"),
        Contact(bobId, "Боб", username = "bob"),
    ), emptyList())

    @Test fun filterCombinesSearchWithSameVipIdentityAsBadge() {
        val vip = setOf(aliceId)
        assertTrue(isVipContact(rows[0], vip))
        assertFalse(isVipContact(rows[1], vip))
        assertEquals(rows, filterContacts(rows, "", false, vip))
        assertEquals(listOf(rows[0]), filterContacts(rows, "", true, vip))
        assertEquals(listOf(rows[0]), filterContacts(rows, "@ALICE", true, vip))
        assertTrue(filterContacts(rows, "bob", true, vip).isEmpty())
        assertEquals(listOf(rows[1]), filterContacts(rows, "bob", false, vip))
        assertTrue(filterContacts(rows, "", true, emptySet()).isEmpty())
        assertEquals(rows, filterContacts(rows, "", false, emptySet()))
    }
}
