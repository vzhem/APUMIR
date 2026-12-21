package com.vladimir.messenger.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.data.group.GroupMembershipTransitions
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupInviteAuthorizationInstrumentedTest {
    @Test
    fun openInviteAdmissionReservesLastUseOnlyOnceUnderConcurrency() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner"))
            dao.insertGroup(GroupEntity(id = "other", title = "Other", ownerId = "owner"))
            dao.insertMember(GroupMemberEntity("g", "owner", role = GroupRole.OWNER))
            dao.insertMember(GroupMemberEntity("other", "owner", role = GroupRole.OWNER))
            dao.insertMember(GroupMemberEntity("g", "member", role = GroupRole.MEMBER))
            dao.insertMember(GroupMemberEntity("g", "banned", isBanned = true))
            dao.insertInvite(GroupInviteEntity(slug = "one", groupId = "g", maxUses = 1))
            assertNull(dao.admitLocalOpenInvite("g", "member", "denied", "one", "", 1L, 10L))
            assertNull(dao.admitLocalOpenInvite("other", "owner", "denied", "one", "", 1L, 10L))
            assertNull(dao.admitLocalOpenInvite("g", "owner", "banned", "one", "", 1L, 10L))
            dao.insertInvite(GroupInviteEntity(slug = "expired", groupId = "g", expiresAtMs = 10L))
            dao.insertInvite(GroupInviteEntity(slug = "approval", groupId = "g", requestApproval = true))
            assertNull(dao.admitLocalOpenInvite("g", "owner", "denied", "expired", "", 1L, 10L))
            assertNull(dao.admitLocalOpenInvite("g", "owner", "denied", "approval", "", 1L, 10L))
            val result = listOf("a", "b").map { id ->
                async(Dispatchers.IO) { id to dao.admitLocalOpenInvite("g", "owner", id, "one", id, 1L, 10L) }
            }.awaitAll()
            val winner = result.single { it.second != null }.first
            val loser = result.single { it.second == null }.first
            assertEquals(1, dao.getInviteBySlug("one")!!.useCount)
            assertNotNull(dao.getMember("g", winner))
            assertNull(dao.getMember("g", loser))
            assertEquals("APPROVED", dao.getJoinRequest("g", winner)!!.status)
            assertNull(dao.getJoinRequest("g", loser))
            assertNull(dao.admitLocalOpenInvite("g", "owner", winner, "one", winner, 1L, 11L))
            assertEquals(1, dao.getInviteBySlug("one")!!.useCount)
            assertFalse(dao.getMember("g", winner)!!.isBanned)
        } finally {
            db.close()
        }
    }

    @Test
    fun requestInspectionKeepsExistingMembershipRegardlessOfRequestStatus() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner"))
            val member = GroupMemberEntity("g", "admin", role = GroupRole.ADMIN,
                permissions = GroupPermissions.Admin.INVITE_USERS)
            dao.insertMember(member)
            for (status in listOf(null, "PENDING", "REJECTED", "APPROVED")) {
                val request = status?.let { GroupJoinRequestEntity("g", "admin", status = it, decidedAtMs = 100L) }
                val state = GroupMembershipTransitions.inspectJoinRequest(dao, "g", "admin", request, 200L)
                assertTrue(state.ignore)
                assertEquals(member, dao.getMember("g", "admin"))
            }
            assertFalse(GroupMembershipTransitions.inspectJoinRequest(dao, "g", "new", null, 200L).ignore)
        } finally {
            db.close()
        }
    }

    @Test
    fun mutationRequiresMatchingGroupCurrentAuthorityAndCorrectLinkState() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g1", title = "One", ownerId = "o1"))
            dao.insertGroup(GroupEntity(id = "g2", title = "Two", ownerId = "o2"))
            dao.insertMember(GroupMemberEntity(groupId = "g1", nodeId = "o1", role = GroupRole.OWNER))
            dao.insertMember(GroupMemberEntity(groupId = "g1", nodeId = "a", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.INVITE_USERS))
            dao.insertMember(GroupMemberEntity(groupId = "g1", nodeId = "b", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.INVITE_USERS, isBanned = true))
            dao.insertMember(GroupMemberEntity(groupId = "g1", nodeId = "m", role = GroupRole.MEMBER))
            dao.insertInvite(GroupInviteEntity(slug = "first", groupId = "g1"))
            dao.insertInvite(GroupInviteEntity(slug = "second", groupId = "g2"))

            assertEquals(0, dao.manageInvite("g1", "o1", "second", delete = false))
            assertEquals(0, dao.manageInvite("g1", "o1", "first", delete = true))
            assertEquals(0, dao.manageInvite("g1", "b", "first", delete = false))
            assertEquals(0, dao.manageInvite("g1", "m", "first", delete = false))
            assertEquals(1, dao.manageInvite("g1", "a", "first", delete = false))
            assertTrue(dao.getInviteBySlug("first")!!.revoked)
            assertEquals(0, dao.manageInvite("g1", "a", "first", delete = false))
            assertEquals(1, dao.manageInvite("g1", "o1", "first", delete = true))
            assertEquals(0, dao.manageInvite("g1", "o1", "first", delete = true))
            assertNull(dao.getInviteBySlug("first"))
            assertNotNull(dao.getInviteBySlug("second"))
        } finally {
            db.close()
        }
    }
    @Test
    fun visibilityChangesOnlyTheActivePrimaryLinkAndRechecksAuthority() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.insertGroup(GroupEntity(id = "g", title = "Group", ownerId = "owner", inviteSlug = "main"))
            dao.insertMember(GroupMemberEntity(groupId = "g", nodeId = "owner", role = GroupRole.OWNER))
            dao.insertMember(GroupMemberEntity(groupId = "g", nodeId = "member", role = GroupRole.MEMBER, permissions = GroupPermissions.Member.CHANGE_INFO))
            dao.insertInvite(GroupInviteEntity(slug = "main", groupId = "g", requestApproval = true))
            dao.insertInvite(GroupInviteEntity(slug = "extra", groupId = "g", requestApproval = true))

            assertEquals(false, dao.changeGroupVisibility("g", "member", true, 100L))
            assertEquals(true, dao.changeGroupVisibility("g", "owner", true, 100L))
            assertEquals(true, dao.getGroupById("g")!!.isPublic)
            assertEquals(false, dao.getInviteBySlug("main")!!.requestApproval)
            assertEquals(true, dao.getInviteBySlug("extra")!!.requestApproval)
            assertEquals(true, dao.changeGroupVisibility("g", "owner", false, 100L))
            assertEquals(true, dao.getInviteBySlug("main")!!.requestApproval)
            assertEquals(1, dao.manageInvite("g", "owner", "main", delete = false))
            assertEquals(true, dao.changeGroupVisibility("g", "owner", true, 100L))
            assertEquals(true, dao.getInviteBySlug("main")!!.revoked)
            assertEquals(true, dao.getInviteBySlug("main")!!.requestApproval)
        } finally {
            db.close()
        }
    }

}
