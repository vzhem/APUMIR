package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.data.local.entity.GroupTopicEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupRankIngressTest {
    private fun member(id: String, role: String, permissions: Long = 0L, banned: Boolean = false) =
        GroupMemberEntity("g1", id, displayName = id, role = role, permissions = permissions, isBanned = banned)

    private fun dao(
        members: MutableMap<String, GroupMemberEntity>,
        topics: MutableMap<String, GroupTopicEntity>,
    ): GroupDao = Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { _, method, args ->
        when (method.name) {
            "getGroupById" -> GroupEntity("g1", "Group", ownerId = "owner")
            "getMember" -> members[args[1] as String]
            "getTopicById" -> topics[args[0] as String]
            "updateMemberRank" -> {
                val id = args[1] as String
                members[id]?.let { members[id] = it.copy(rank = args[2] as Int) }
                Unit
            }
            "updateTopicGate" -> {
                val id = args[0] as String
                topics[id]?.let { topics[id] = it.copy(minRank = args[1] as Int, accessMode = args[2] as Int) }
                Unit
            }
            else -> error("Unexpected GroupDao call: ${method.name}")
        }
    } as GroupDao

    @Test
    fun memberRankRequiresAssignRightAndPinsOwner() = runBlocking {
        val members = mutableMapOf(
            "owner" to member("owner", GroupRole.OWNER).copy(rank = 5), // задача 85: владелец - всегда 5
            "me" to member("me", GroupRole.MEMBER),
            "admin" to member("admin", GroupRole.ADMIN, GroupPermissions.Admin.ASSIGN_RANKS),
            "plain" to member("plain", GroupRole.ADMIN, GroupPermissions.Admin.MANAGE_TOPICS),
            "target" to member("target", GroupRole.MEMBER),
        )
        val ingress = GroupRankIngress(dao(members, mutableMapOf()), meProvider = { "me" })

        // Админ с ASSIGN_RANKS ставит ранг.
        assertTrue(ingress.receive("admin", GroupRankWire.buildMemberRank("g1", "target", 2)))
        assertEquals(2, members.getValue("target").rank)

        // Админ без права — нет.
        assertTrue(ingress.receive("plain", GroupRankWire.buildMemberRank("g1", "target", 4)))
        assertEquals(2, members.getValue("target").rank)

        // Владелец — всегда; но его собственный ранг кадром не тронуть.
        assertTrue(ingress.receive("owner", GroupRankWire.buildMemberRank("g1", "target", 5)))
        assertEquals(5, members.getValue("target").rank)
        assertTrue(ingress.receive("owner", GroupRankWire.buildMemberRank("g1", "owner", 1)))
        assertEquals(5, members.getValue("owner").rank)

        // Забаненный локальный участник кадр не применяет.
        members["me"] = member("me", GroupRole.MEMBER, banned = true)
        assertTrue(ingress.receive("admin", GroupRankWire.buildMemberRank("g1", "target", 3)))
        assertEquals(5, members.getValue("target").rank)
    }

    @Test
    fun topicGateRequiresManageTopicsRight() = runBlocking {
        val topics = mutableMapOf("t1" to GroupTopicEntity("t1", "g1", "News"))
        val members = mutableMapOf(
            "owner" to member("owner", GroupRole.OWNER).copy(rank = 5), // задача 85: владелец - всегда 5
            "me" to member("me", GroupRole.MEMBER),
            "admin" to member("admin", GroupRole.ADMIN, GroupPermissions.Admin.MANAGE_TOPICS),
            "plain" to member("plain", GroupRole.ADMIN, GroupPermissions.Admin.ASSIGN_RANKS),
        )
        val ingress = GroupRankIngress(dao(members, topics), meProvider = { "me" })

        assertTrue(ingress.receive("plain", GroupRankWire.buildTopicGate("g1", "t1", 3, TopicAccess.HIDDEN)))
        assertEquals(1, topics.getValue("t1").minRank)

        assertTrue(ingress.receive("admin", GroupRankWire.buildTopicGate("g1", "t1", 3, TopicAccess.READONLY)))
        assertEquals(3, topics.getValue("t1").minRank)
        assertEquals(TopicAccess.READONLY, topics.getValue("t1").accessMode)

        // Чужая группа в кадре не применяется к локальной теме.
        assertTrue(ingress.receive("admin", GroupRankWire.buildTopicGate("gX", "t1", 5, TopicAccess.HIDDEN)))
        assertEquals(3, topics.getValue("t1").minRank)
        assertFalse(topics.getValue("t1").minRank == 5)
    }

    @Test
    fun rankFramesRoundTripAndRejectGarbage() {
        val m = GroupRankWire.parseMemberRank(GroupRankWire.buildMemberRank("g1", "n2", 4))
        assertEquals("g1", m?.groupId)
        assertEquals("n2", m?.targetId)
        assertEquals(4, m?.rank)
        assertEquals(null, GroupRankWire.parseMemberRank("APUGRP1|mrank|g1|n2|9"))
        assertEquals(null, GroupRankWire.parseMemberRank("APUGRP1|mrank|g1||3"))
        assertEquals(null, GroupRankWire.parseMemberRank("APUGRP1|mrank|g1|n2"))

        val t = GroupRankWire.parseTopicGate(GroupRankWire.buildTopicGate("g1", "t1", 2, TopicAccess.LOCKED))
        assertEquals(2, t?.minRank)
        assertEquals(TopicAccess.LOCKED, t?.accessMode)
        assertEquals(null, GroupRankWire.parseTopicGate("APUGRP1|tgate|g1|t1|0|1"))
        assertEquals(null, GroupRankWire.parseTopicGate("APUGRP1|tgate|g1|t1|3|7"))
        assertTrue(GroupRankWire.isPacket("APUGRP1|mrank|g1|n2|3"))
        assertFalse(GroupRankWire.isPacket("APUGRP1|msg|g1|text"))
    }
}
