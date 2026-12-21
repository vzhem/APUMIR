package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GroupJoinDecisionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun unauthorizedOrUnknownDecisionDoesNotRemoveQueuedRequest() {
        val store = MyJoinRequestStore(folder.root)
        val outbox = GroupJoinOutbox(folder.root)
        store.upsert(MyJoinRequestStore.Entry("g", requestedAtMs = 1, recipients = listOf("owner")))
        outbox.put(GroupJoinOutbox.Entry("g", "me", "", "", listOf("owner"), 1, 0, 0))
        val dao = Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { _, _, _ ->
            error("DAO must not be called")
        } as GroupDao
        val handler = GroupJoinRequests(dao, outbox, store, { 10 }, { "me" }, { "me" },
            CoroutineScope(Dispatchers.Unconfined), { _, _, _ -> }, { _, _, _, _ -> }, 100)

        handler.acceptMyDecision("g", "stranger", true)
        handler.acceptMyDecision("unknown", "owner", false)
        assertEquals(MyJoinRequestStore.PENDING, store.get("g")?.status)
        assertEquals(listOf("g"), outbox.all().map { it.groupId })

        handler.acceptMyDecision("g", "owner", true)
        assertEquals(MyJoinRequestStore.APPROVED, store.get("g")?.status)
        assertEquals(10L, store.get("g")?.decidedAtMs)
        assertTrue(outbox.all().isEmpty())
    }
}
