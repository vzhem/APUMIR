package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.local.dao.PendingJoinRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Вкладка «Заявки» главного экрана (владелец, 2026-12-28): видна только
 * когда есть заявки, которые этот телефон вправе решить сам. Фильтр обязан
 * совпадать с тем, что примет `GroupDao.resolveJoin`, иначе вкладка врала
 * бы в обе стороны: показывала нерешаемое или прятала решаемое.
 */
class InboxJoinRequestsTest {

    private fun row(
        groupId: String = "g1",
        nodeId: String = "applicant",
        ownerId: String = "owner",
        myRole: String? = GroupRole.OWNER,
        myPermissions: Long? = 0L,
        myBanned: Boolean? = false,
        groupIsLeft: Boolean = false,
        displayName: String = "Аня",
    ) = PendingJoinRow(
        groupId = groupId,
        nodeId = nodeId,
        displayName = displayName,
        note = "",
        requestedAtMs = 100L,
        groupTitle = "Друзья",
        isChannel = false,
        ownerId = ownerId,
        groupIsLeft = groupIsLeft,
        myRole = myRole,
        myPermissions = myPermissions,
        myBanned = myBanned,
    )

    @Test
    fun ownerSeesRequest() {
        val out = decidableJoinRequests(listOf(row(ownerId = "me", myRole = GroupRole.OWNER)), "me")
        assertEquals(1, out.size)
        assertEquals("applicant", out[0].nodeId)
        assertEquals("g1", out[0].groupId)
    }

    @Test
    fun adminWithInvitePermissionSeesRequest() {
        val out = decidableJoinRequests(
            listOf(row(myRole = GroupRole.ADMIN, myPermissions = GroupPermissions.Admin.INVITE_USERS)),
            "me",
        )
        assertEquals(1, out.size)
    }

    @Test
    fun adminWithoutInvitePermissionDoesNotSeeRequest() {
        val out = decidableJoinRequests(
            listOf(row(myRole = GroupRole.ADMIN, myPermissions = 0L)),
            "me",
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun plainMemberDoesNotSeeRequest() {
        val out = decidableJoinRequests(listOf(row(myRole = GroupRole.MEMBER)), "me")
        assertTrue(out.isEmpty())
    }

    @Test
    fun bannedOwnerDoesNotSeeRequest() {
        val out = decidableJoinRequests(
            listOf(row(ownerId = "me", myRole = GroupRole.OWNER, myBanned = true)),
            "me",
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun leftGroupDoesNotSeeRequest() {
        val out = decidableJoinRequests(listOf(row(ownerId = "me", groupIsLeft = true)), "me")
        assertTrue(out.isEmpty())
    }

    @Test
    fun ownRequestDoesNotSee() {
        val out = decidableJoinRequests(listOf(row(nodeId = "me", ownerId = "me")), "me")
        assertTrue(out.isEmpty())
    }

    @Test
    fun requestFromGroupOwnerDoesNotSee() {
        val out = decidableJoinRequests(listOf(row(nodeId = "owner")), "me")
        assertTrue(out.isEmpty())
    }

    @Test
    fun withoutMemberRowDoesNotSee() {
        // resolveJoin требует мою строку участника; владельца без неё
        // база заявку решить не даст — и вкладка показывать не должна.
        val out = decidableJoinRequests(
            listOf(row(ownerId = "me", myRole = null, myPermissions = null, myBanned = null)),
            "me",
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun blankMeSeesNothing() {
        assertTrue(decidableJoinRequests(listOf(row(ownerId = "me")), "").isEmpty())
    }

    @Test
    fun onlyDecidableSurviveMixedList() {
        val rows = listOf(
            row(groupId = "g1", ownerId = "me"),
            row(groupId = "g2", myRole = GroupRole.MEMBER),
            row(groupId = "g3", nodeId = "second", ownerId = "other", myRole = GroupRole.ADMIN,
                myPermissions = GroupPermissions.Admin.INVITE_USERS),
        )
        val out = decidableJoinRequests(rows, "me")
        assertEquals(listOf("g1", "g3"), out.map { it.groupId })
    }
}
