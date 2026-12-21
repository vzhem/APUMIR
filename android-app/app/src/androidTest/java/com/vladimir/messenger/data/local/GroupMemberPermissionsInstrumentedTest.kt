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
