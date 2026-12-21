package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupOwnMembershipTest {
    @Test fun waitsForIdentityAndObservesOnlyOwnRoleIncludingBanAndRemoval() = runTest {
        var id: String? = null
        val row = MutableStateFlow<GroupMemberEntity?>(GroupMemberEntity("g", "me", role = GroupRole.ADMIN))
        val requested = mutableListOf<String>()
        val values = mutableListOf<MemberSummary?>()
        val job = backgroundScope.launch {
            observeOwnMembership({ id }, { requested.add(it); row }, retryDelayMs = 100).collect { values.add(it) }
        }
        runCurrent()
        assertNull(values.last())
        assertTrue(requested.isEmpty())
        id = "me"
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("me"), requested)
        assertTrue(values.last()!!.isMe)
        assertEquals(GroupRole.ADMIN, values.last()!!.role)
        row.value = row.value!!.copy(isBanned = true, role = GroupRole.MEMBER)
        runCurrent()
        assertTrue(values.last()!!.isBanned)
        assertEquals(GroupRole.MEMBER, values.last()!!.role)
        row.value = null
        runCurrent()
        assertNull(values.last())
        job.cancel()
    }
}
