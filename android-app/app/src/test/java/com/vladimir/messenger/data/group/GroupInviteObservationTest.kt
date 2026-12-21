package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupInviteObservationTest {
    @Test fun metadataChangeCancelsOldShorteningAndEmitsNewOwner() = runTest {
        val groups = MutableStateFlow<GroupEntity?>(GroupEntity("g", "Old", ownerId = "old"))
        val invites = MutableStateFlow(listOf(GroupInviteEntity(slug = "slug", groupId = "g")))
        val blocked = CompletableDeferred<String>()
        val observed = mutableListOf<List<InviteSummary>>()
        var cancelled = false
        val job = backgroundScope.launch {
            observeGroupInvites(groups, invites, { entity, owner, channel, title ->
                InviteSummary(entity.slug, entity.groupId, "$owner/$channel/$title", 0, null, 0, 0, false, false)
            }, { link ->
                if (link.startsWith("old/")) try { blocked.await() } finally { cancelled = true }
                else "short:$link"
            }).collect { observed.add(it) }
        }
        runCurrent()
        assertEquals("old/false/Old", observed.last().single().link)
        groups.value = groups.value!!.copy(ownerId = "new", isChannel = true, title = "New")
        runCurrent()
        assertTrue(cancelled)
        assertEquals("new/true/New", observed.last().single().link)
        assertEquals("short:new/true/New", observed.last().single().shareLink)
        assertFalse(observed.any { list -> list.any { it.shareLink == "short:old/false/Old" } })
        groups.value = groups.value!!.copy(isLeft = true)
        runCurrent()
        assertTrue(observed.last().isEmpty())
        job.cancel()
    }
}
