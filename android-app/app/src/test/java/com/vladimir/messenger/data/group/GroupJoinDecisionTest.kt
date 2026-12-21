package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import java.lang.reflect.Proxy
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GroupJoinDecisionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun unauthorizedDecisionDoesNotSuppressLaterAuthorizedDecision() = runBlocking {
        val group = GroupEntity("g", "Group", ownerId = "owner")
        val members = listOf(
            GroupMemberEntity("g", "me", role = GroupRole.MEMBER),
            GroupMemberEntity("g", "owner", role = GroupRole.OWNER),
            GroupMemberEntity("g", "stranger", role = GroupRole.MEMBER),
        )
        var request = GroupJoinRequestEntity("g", "applicant", status = "PENDING")
        var deliveries = 0
        val dao = Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { _, method, args ->
            when (method.name) {
                "getGroupById" -> group
                "getMember" -> members.firstOrNull { it.nodeId == args[1] }
                "getMembers" -> members
                "getJoinRequest" -> request
                "updateJoinRequestStatus" -> { request = request.copy(status = args[2] as String); Unit }
                else -> error("Unexpected DAO call: ${method.name}")
            }
        } as GroupDao
        val handler = GroupJoinRequests(dao, null, null, { 10 }, { "me" }, { "me" },
            CoroutineScope(Dispatchers.Unconfined), { _, _, _ -> deliveries++ }, { _, _, _, _ -> }, 100)
        val packet = GroupWire.Packet.JoinDecision("g", "applicant", true)
        handler.handleForeignDecision(packet, "stranger")
        assertEquals("PENDING", request.status)
        assertEquals(0, deliveries)
        handler.handleForeignDecision(packet, "owner")
        assertEquals("APPROVED", request.status)
        assertEquals(1, deliveries)
        handler.handleForeignDecision(packet, "owner")
        assertEquals(1, deliveries)
    }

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
