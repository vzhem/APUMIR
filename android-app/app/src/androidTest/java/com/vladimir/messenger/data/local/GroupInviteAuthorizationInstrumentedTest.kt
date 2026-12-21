package com.vladimir.messenger.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupInviteAuthorizationInstrumentedTest {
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
