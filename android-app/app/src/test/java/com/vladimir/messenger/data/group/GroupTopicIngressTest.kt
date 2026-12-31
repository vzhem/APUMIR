package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.data.local.entity.GroupTopicEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GroupTopicIngressTest {
    @Test
    fun topicChangesRequireCurrentAdminCapabilityAndActiveLocalMembership() = runBlocking {
        val topics = mutableMapOf<String, GroupTopicEntity>()
        val members = mutableMapOf(
            "owner" to member("owner", GroupRole.OWNER),
            "me" to member("me", GroupRole.MEMBER),
            "admin" to member("admin", GroupRole.ADMIN, GroupPermissions.Admin.MANAGE_TOPICS),
        )
        val dao = groupDao(group(), members, topics)
        val ingress = GroupTopicIngress(dao, messageDao(mutableListOf()), clock = { 77L })
        val created = GroupWire.Packet.TopicCreated("g1", "topic", "News", "📌")

        ingress.create("me", "admin", created)
        assertEquals("News", topics.getValue("topic").name)
        assertEquals(77L, topics.getValue("topic").createdAtMs)

        val updated = GroupWire.Packet.TopicUpdated("g1", "topic", "Updates", "🗞️")
        ingress.update("me", "admin", updated)
        assertEquals("Updates", topics.getValue("topic").name)
        assertEquals("🗞️", topics.getValue("topic").iconEmoji)

        members["admin"] = member("admin", GroupRole.MEMBER, GroupPermissions.Admin.MANAGE_TOPICS)
        ingress.create("me", "admin", created.copy(topicId = "demoted"))
        assertFalse(topics.containsKey("demoted"))

        members["admin"] = member("admin", GroupRole.ADMIN, GroupPermissions.Admin.MANAGE_TOPICS)
        members["me"] = member("me", GroupRole.MEMBER, banned = true)
        ingress.create("me", "admin", created.copy(topicId = "banned-local"))
        assertFalse(topics.containsKey("banned-local"))
    }

    @Test
    fun staleOwnerRoleDoesNotCreateTopicsAndOnlyMissingTopicsAreApplied() = runBlocking {
        val topics = mutableMapOf<String, GroupTopicEntity>()
        topics["existing"] = GroupTopicEntity("existing", "g1", "Original")
        val members = mutableMapOf(
            "owner" to member("owner", GroupRole.OWNER),
            "me" to member("me", GroupRole.MEMBER),
            "stale" to member("stale", GroupRole.OWNER, GroupPermissions.Admin.MANAGE_TOPICS),
            "admin" to member("admin", GroupRole.ADMIN, GroupPermissions.Admin.MANAGE_TOPICS),
        )
        val ingress = GroupTopicIngress(
            groupDao(group(), members, topics), messageDao(mutableListOf()), clock = { 99L },
        )

        ingress.create("me", "stale", GroupWire.Packet.TopicCreated("g1", "spoofed", "Spoofed", ""))
        assertFalse(topics.containsKey("spoofed"))

        val packet = GroupWire.Packet.Topics(
            "g1", listOf(
                GroupWire.TopicEntry("existing", "Overwritten", ""),
                GroupWire.TopicEntry("new", "New", "✨"),
            ),
        )
        ingress.apply("me", "admin", packet)
        assertEquals("Original", topics.getValue("existing").name)
        assertEquals("New", topics.getValue("new").name)
        assertEquals("admin", topics.getValue("new").ownerId)
    }

    @Test
    fun topicsSnapshotCarriesRankGateForNewAndExisting() = runBlocking {
        val topics = mutableMapOf(
            "existing" to GroupTopicEntity("existing", "g1", "Original"),
            "new" to GroupTopicEntity("new", "g1", "New"),
        )
        val members = mutableMapOf(
            "owner" to member("owner", GroupRole.OWNER),
            "me" to member("me", GroupRole.MEMBER),
            "admin" to member("admin", GroupRole.ADMIN, GroupPermissions.Admin.MANAGE_TOPICS),
        )
        val ingress = GroupTopicIngress(
            groupDao(group(), members, topics), messageDao(mutableListOf()), clock = { 5L },
        )
        val packet = GroupWire.Packet.Topics(
            "g1", listOf(
                GroupWire.TopicEntry("existing", "Original", "", minRank = 3, accessMode = TopicAccess.READONLY),
                GroupWire.TopicEntry("fresh", "Fresh", "", minRank = 4, accessMode = TopicAccess.HIDDEN),
            ),
        )
        ingress.apply("me", "admin", packet)
        assertEquals(3, topics.getValue("existing").minRank)
        assertEquals(TopicAccess.READONLY, topics.getValue("existing").accessMode)
        assertEquals(4, topics.getValue("fresh").minRank)
        assertEquals(TopicAccess.HIDDEN, topics.getValue("fresh").accessMode)
    }

    private fun group() = GroupEntity("g1", "Group", ownerId = "owner")

    private fun member(
        id: String,
        role: String,
        permissions: Long = 0L,
        banned: Boolean = false,
    ) = GroupMemberEntity(
        groupId = "g1", nodeId = id, role = role, permissions = permissions, isBanned = banned,
    )

    private fun groupDao(
        group: GroupEntity,
        members: MutableMap<String, GroupMemberEntity>,
        topics: MutableMap<String, GroupTopicEntity>,
    ): GroupDao = Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) {
        _, method, args ->
        when (method.name) {
            "getGroupById" -> group.takeIf { it.id == args[0] }
            "getMember" -> members[args[1] as String]
            "getTopicById" -> topics[args[0] as String]
            "insertTopic" -> { val row = args[0] as GroupTopicEntity; topics[row.id] = row; Unit }
            "renameTopic" -> {
                val id = args[0] as String
                topics[id]?.let { topics[id] = it.copy(name = args[1] as String) }
                Unit
            }
            "updateTopicIcon" -> {
                val id = args[0] as String
                topics[id]?.let { topics[id] = it.copy(iconEmoji = args[1] as String) }
                Unit
            }
            // Задача 84: снимок тем несёт minRank/accessMode.
            "updateTopicGate" -> {
                val id = args[0] as String
                topics[id]?.let {
                    topics[id] = it.copy(minRank = args[1] as Int, accessMode = args[2] as Int)
                }
                Unit
            }
            "updateMemberRank" -> {
                Unit
            }
            "deleteTopic" -> { topics.remove(args[0] as String); Unit }
            else -> error("Unexpected GroupDao call: ${method.name}")
        }
    } as GroupDao

    private fun messageDao(deletedTopics: MutableList<String>): MessageDao =
        Proxy.newProxyInstance(MessageDao::class.java.classLoader, arrayOf(MessageDao::class.java)) {
            _, method, args ->
            when (method.name) {
                "deleteTopicMessages" -> { deletedTopics.add(args[1] as String); 0 }
                else -> error("Unexpected MessageDao call: ${method.name}")
            }
        } as MessageDao

    @Test
    fun topicDeleteRequiresAdminCapabilityAndSparesGeneral() = runBlocking {
        val topics = mutableMapOf(
            "topic" to GroupTopicEntity("topic", "g1", "News"),
            "general" to GroupTopicEntity("general", "g1", "General", isGeneral = true),
        )
        val members = mutableMapOf(
            "owner" to member("owner", GroupRole.OWNER),
            "me" to member("me", GroupRole.MEMBER),
            "admin" to member("admin", GroupRole.ADMIN, GroupPermissions.Admin.MANAGE_TOPICS),
        )
        val deleted = mutableListOf<String>()
        val ingress = GroupTopicIngress(
            groupDao(group(), members, topics), messageDao(deleted), clock = { 1L },
        )

        // Служебная General не удаляется даже админским пакетом.
        ingress.delete("me", "admin", GroupWire.Packet.TopicDeleted("g1", "general"))
        assertEquals(true, topics.containsKey("general"))
        assertEquals(emptyList<String>(), deleted)

        // Обычная тема удаляется вместе с сообщениями (запись в fake MessageDao).
        ingress.delete("me", "admin", GroupWire.Packet.TopicDeleted("g1", "topic"))
        assertFalse(topics.containsKey("topic"))
        assertEquals(listOf("topic"), deleted)

        // Разжалованный админ тему удалить не может.
        topics["topic"] = GroupTopicEntity("topic", "g1", "News")
        members["admin"] = member("admin", GroupRole.ADMIN, permissions = 0L)
        ingress.delete("me", "admin", GroupWire.Packet.TopicDeleted("g1", "topic"))
        assertEquals(true, topics.containsKey("topic"))
    }
}
