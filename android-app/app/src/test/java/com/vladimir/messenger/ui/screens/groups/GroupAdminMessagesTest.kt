package com.vladimir.messenger.ui.screens.groups

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupAdminMessagesTest {
    @Test fun newerResultsReplaceOldAndStaleDismissCannotClearThem() {
        val first = GroupAdminUiState().withError("failed")
        assertEquals("failed", first.error)
        assertNull(first.notice)
        val success = first.withNotice("saved")
        assertNull(success.error)
        assertEquals("saved", success.notice)
        assertEquals(success, success.dismissMessage(first.messageVersion))
        val repeated = success.withNotice("saved")
        assertEquals(repeated, repeated.dismissMessage(success.messageVersion))
        val dismissed = repeated.dismissMessage(repeated.messageVersion)
        assertNull(dismissed.error)
        assertNull(dismissed.notice)
        val error = dismissed.withError("again")
        assertNull(error.notice)
        assertEquals("again", error.error)
    }
}
