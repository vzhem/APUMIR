package com.vladimir.messenger.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.data.local.entity.GroupTopicEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real Room/SQLite coverage: the JVM proxy tests do not model transaction scheduling. */
@RunWith(AndroidJUnit4::class)
class GroupMemberPermissionsInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "group_member_permissions_instrumented.db"

    @Test
    fun localRequestDecisionChecksVersionAuthorityAndCommitsMembershipOnce() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner"))
            dao.insertMember(GroupMemberEntity("g", "owner", role = GroupRole.OWNER))
            dao.insertMember(GroupMemberEntity("g", "admin", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.INVITE_USERS))
            dao.insertMember(GroupMemberEntity("g", "banned", role = GroupRole.MEMBER, isBanned = true))
            dao.insertJoinRequest(GroupJoinRequestEntity("g", "applicant", displayName = "Applicant", requestedAtMs = 42L))
            assertNull(dao.decideLocalJoinRequest("g", "admin", "applicant", 41L, true, 100L))
            assertNull(dao.decideLocalJoinRequest("g", "banned", "applicant", 42L, true, 100L))
            assertNull(dao.getMember("g", "applicant"))
            assertEquals("PENDING", dao.getJoinRequest("g", "applicant")!!.status)
            val decisions = listOf(true, false).map { approve ->
                async(Dispatchers.IO) { dao.decideLocalJoinRequest("g", "admin", "applicant", 42L, approve, 100L) }
            }.awaitAll()
            assertEquals(1, decisions.count { it != null })
            val result = dao.getJoinRequest("g", "applicant")!!
            if (result.status == "APPROVED") assertNotNull(dao.getMember("g", "applicant"))
            else { assertEquals("REJECTED", result.status); assertNull(dao.getMember("g", "applicant")) }
            assertNull(dao.decideLocalJoinRequest("g", "owner", "applicant", 42L, true, 101L))

            dao.insertJoinRequest(GroupJoinRequestEntity("g", "banned", requestedAtMs = 50L))
            assertNull(dao.decideLocalJoinRequest("g", "owner", "banned", 50L, true, 101L))
            assertTrue(dao.getMember("g", "banned")!!.isBanned)
            assertEquals("PENDING", dao.getJoinRequest("g", "banned")!!.status)
            dao.insertJoinRequest(GroupJoinRequestEntity("g", "admin", requestedAtMs = 60L))
            assertNotNull(dao.decideLocalJoinRequest("g", "owner", "admin", 60L, true, 101L))
            assertEquals(GroupRole.ADMIN, dao.getMember("g", "admin")!!.role)
        } finally {
            db.close()
        }
    }

    @Test
    fun enablingTopicsAndFlatCreationCannotCreateTwoTopics() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            repeat(20) { index ->
                val groupId = "race$index"
                dao.insertGroup(GroupEntity(id = groupId, title = "Group", ownerId = "owner", topicsEnabled = false))
                dao.insertMember(GroupMemberEntity(groupId, "owner", role = GroupRole.OWNER))
                val flat = async(Dispatchers.IO) { dao.ensureFlatGroupTopic(groupId, "owner", "$groupId:general", 10L) }
                val enabled = async(Dispatchers.IO) { dao.enableGroupTopics(groupId, "owner", "$groupId:new", 10L) }
                flat.await()
                assertNotNull(enabled.await())
                assertEquals(1, dao.getTopics(groupId).size)
                assertEquals(dao.getTopics(groupId).single().id, dao.getGeneralTopic(groupId)!!.id)
                assertTrue(dao.getGroupById(groupId)!!.topicsEnabled)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun enablingTopicsRequiresCapabilityAndAtomicallyPreservesOrCreatesGeneral() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner", topicsEnabled = false))
            dao.insertMember(GroupMemberEntity("g", "owner", role = GroupRole.OWNER))
            dao.insertMember(GroupMemberEntity("g", "info", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.CHANGE_INFO))
            dao.insertMember(GroupMemberEntity("g", "topics", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.MANAGE_TOPICS))
            dao.insertTopic(GroupTopicEntity(id = "flat", groupId = "g", name = "Old", messageCount = 17))
            assertNull(dao.enableGroupTopics("g", "info", "unused", 10L))
            assertFalse(dao.getGroupById("g")!!.topicsEnabled)
            val result = dao.enableGroupTopics("g", "topics", "unused", 10L)!!
            assertTrue(result.changed)
            assertFalse(result.created)
            assertEquals("flat", result.topic.id)
            assertTrue(dao.getGeneralTopic("g")!!.isGeneral)
            assertEquals(17, dao.getTopicById("flat")!!.messageCount)
            assertFalse(dao.enableGroupTopics("g", "owner", "unused", 11L)!!.changed)

            dao.insertGroup(GroupEntity(id = "channel", title = "Channel", ownerId = "owner", topicsEnabled = false, isChannel = true))
            dao.insertMember(GroupMemberEntity("channel", "owner", role = GroupRole.OWNER))
            assertNull(dao.enableGroupTopics("channel", "owner", "new", 10L))
            assertFalse(dao.getGroupById("channel")!!.topicsEnabled)

            dao.insertGroup(GroupEntity(id = "new", title = "New", ownerId = "owner", topicsEnabled = false))
            dao.insertMember(GroupMemberEntity("new", "owner", role = GroupRole.OWNER))
            assertNull(dao.enableGroupTopics("new", "owner", "flat", 10L))
            assertFalse(dao.getGroupById("new")!!.topicsEnabled)
            val concurrent = listOf("new1", "new2").map { id ->
                async(Dispatchers.IO) { dao.enableGroupTopics("new", "owner", id, 10L) }
            }.awaitAll()
            assertTrue(concurrent.all { it != null })
            assertEquals(1, concurrent.count { it!!.created })
            assertEquals(1, dao.getTopics("new").size)
            assertNotNull(dao.getGeneralTopic("new"))
            assertEquals("g", dao.getTopicById("flat")!!.groupId)
        } finally {
            db.close()
        }
    }

    @Test
    fun observeOneMembershipIncludesBanAndRespectsGroupAndNode() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner"))
            dao.insertGroup(GroupEntity(id = "other", title = "Other", ownerId = "owner"))
            dao.insertMember(GroupMemberEntity(groupId = "g", nodeId = "me", role = GroupRole.ADMIN, isBanned = true))
            dao.insertMember(GroupMemberEntity(groupId = "other", nodeId = "me", role = GroupRole.MEMBER))
            assertTrue(dao.observeMember("g", "me").first()!!.isBanned)
            assertEquals(GroupRole.MEMBER, dao.observeMember("other", "me").first()!!.role)
            assertNull(dao.observeMember("g", "unknown").first())
            dao.deleteMember("g", "me")
            assertNull(dao.observeMember("g", "me").first())
        } finally {
            db.close()
        }
    }

    @Test
    fun explicitZeroSurvivesReopenAndPreservesDependentRows() = runBlocking {
        context.deleteDatabase(databaseName)
        var db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
        try {
            var dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner"))
            dao.insertMember(GroupMemberEntity(groupId = "g", nodeId = "owner", role = GroupRole.OWNER))
            dao.insertTopic(GroupTopicEntity(id = "topic", groupId = "g", name = "General"))
            dao.insertInvite(GroupInviteEntity(slug = "invite", groupId = "g"))
            dao.insertJoinRequest(GroupJoinRequestEntity(groupId = "g", nodeId = "applicant"))

            assertEquals(GroupPermissions.Member.DEFAULT, GroupPermissions.decodedGroupMemberMask(dao.getGroupById("g")!!.memberPermissions))
            for (entry in GroupPermissions.Member.entries) {
                assertTrue(dao.changeGroupMemberPermissionFlag("g", "owner", entry.flag, false))
            }
            assertEquals(GroupPermissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG, dao.getGroupById("g")!!.memberPermissions)
            db.close()

            db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
            dao = db.groupDao()
            assertEquals(0L, GroupPermissions.decodedGroupMemberMask(dao.getGroupById("g")!!.memberPermissions))
            assertNotNull(dao.getMember("g", "owner"))
            assertNotNull(dao.getTopicById("topic"))
            assertNotNull(dao.getInviteBySlug("invite"))
            assertNotNull(dao.getJoinRequest("g", "applicant"))
            assertTrue(dao.changeGroupMemberPermissionFlag("g", "owner", GroupPermissions.Member.SEND_MESSAGES, true))
            assertEquals(GroupPermissions.Member.SEND_MESSAGES, GroupPermissions.decodedGroupMemberMask(dao.getGroupById("g")!!.memberPermissions))
        } finally {
            db.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun concurrentChangesOfDifferentFlagsDoNotOverwriteEachOther() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner"))
            dao.insertMember(GroupMemberEntity(groupId = "g", nodeId = "owner", role = GroupRole.OWNER))
            val first = GroupPermissions.Member.SEND_MESSAGES
            val second = GroupPermissions.Member.SEND_MEDIA
            repeat(30) {
                assertTrue(dao.changeGroupMemberPermissions("g", "owner", 0L))
                val results = listOf(first, second).map { flag ->
                    async(Dispatchers.IO) { dao.changeGroupMemberPermissionFlag("g", "owner", flag, true) }
                }.awaitAll()
                assertTrue(results.all { it })
                assertEquals(first or second, GroupPermissions.decodedGroupMemberMask(dao.getGroupById("g")!!.memberPermissions))
            }
            assertFalse(dao.changeGroupMemberPermissionFlag("g", "owner", first or second, false))
            assertEquals(first or second, GroupPermissions.decodedGroupMemberMask(dao.getGroupById("g")!!.memberPermissions))
        } finally {
            db.close()
        }
    }
}
