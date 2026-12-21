package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.data.local.entity.GroupBlockMutationEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** JVM: выполняем настоящие тела @Transaction на маленькой модели запросов, не эмулируя SQL. */
class GroupAuthorityDaoTest {
    private var group = GroupEntity("g", "Test", ownerId = "o")
    private val blockMutations = mutableMapOf<String, GroupBlockMutationEntity>()
    private val rows = listOf(
        GroupMemberEntity("g", "o", role = GroupRole.OWNER),
        GroupMemberEntity("g", "a", displayName = "Анна", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.DEFAULT),
        GroupMemberEntity("g", "m"),
    ).associateBy { it.nodeId }.toMutableMap()

    private val dao = Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { proxy, method, args ->
        when (method.name) {
            "getGroupById" -> group
            "getMember" -> rows[args[1]]
            "getAdmins" -> rows.values.filter { !it.isBanned && GroupRole.isAdminOrOwner(it.role) }
            "getBlockMutation" -> blockMutations[args[1] as String]
            "putBlockMutation" -> { val item = args[0] as GroupBlockMutationEntity; blockMutations[item.nodeId] = item; Unit }
            "updateMemberRole" -> {
                val id = args[1] as String
                rows[id] = rows.getValue(id).copy(role = args[2] as String, permissions = args[3] as Long)
                Unit
            }
            "updateMemberPermissions" -> {
                val id = args[1] as String
                rows[id] = rows.getValue(id).copy(permissions = args[2] as Long)
                Unit
            }
            "updateMemberBanned" -> {
                val id = args[1] as String
                rows[id] = rows.getValue(id).copy(isBanned = args[2] as Boolean)
                Unit
            }
            "updateGroupMemberPermissions" -> {
                group = group.copy(memberPermissions = args[1] as Long)
                Unit
            }
            "insertMember" -> { val row = args[0] as GroupMemberEntity; rows[row.nodeId] = row; Unit }
            "deleteMember" -> { rows.remove(args[1] as String); Unit }
            "markLeft" -> { group = group.copy(isLeft = true); Unit }
            "updateGroupOwner" -> { group = group.copy(ownerId = args[1] as String); Unit }
            "countMembers" -> rows.size
            "updateMemberCount" -> Unit
            else -> {
                // Invoke Kotlin @Transaction bodies through the generated bridge.
                val impl = Class.forName(GroupDao::class.java.name + "\$DefaultImpls")
                impl.getMethod(method.name, GroupDao::class.java, *method.parameterTypes).invoke(null, proxy, *args)
            }
        }
    } as GroupDao

    @Test fun transferRequiresActiveAdminAndExpectedOwner() = runBlocking {
        assertFalse(dao.commitOwnership("g", "o", "m", true, null, 1))
        assertFalse(dao.commitOwnership("g", "o", "unknown", true, null, 1))
        val admin = rows.getValue("a")
        rows["a"] = admin.copy(isBanned = true)
        assertFalse(dao.commitOwnership("g", "o", "a", true, null, 1))
        rows["a"] = admin
        assertTrue(dao.commitOwnership("g", "o", "a", true, null, 1))
        assertFalse(dao.commitOwnership("g", "o", "a", true, null, 1))
        assertEquals("a", group.ownerId)
        assertEquals(GroupRole.ADMIN, rows.getValue("o").role)
        assertEquals(GroupPermissions.Admin.ALL, rows.getValue("o").permissions)
        assertEquals("a", rows.values.single { it.role == GroupRole.OWNER }.nodeId)
    }

    @Test fun ownershipClaimDemotesBannedFormerOwnerWithoutClearingBan() = runBlocking {
        rows["o"] = rows.getValue("o").copy(isBanned = true)
        val now = GroupOwnership.ADMIN_SILENCE_MS + 2L
        assertTrue(dao.commitOwnership("g", "o", "a", false, 1L, now))
        assertEquals("a", group.ownerId)
        assertEquals(GroupRole.ADMIN, rows.getValue("o").role)
        assertTrue(rows.getValue("o").isBanned)
    }

    @Test fun inheritanceChecksStrictSilenceAndMembership() = runBlocking {
        val at = GroupOwnership.ADMIN_SILENCE_MS + 1
        assertFalse(dao.commitOwnership("g", "o", "a", false, 0, at))
        assertFalse(dao.commitOwnership("g", "o", "a", false, 1, at))
        assertFalse(dao.commitOwnership("g", "o", "m", false, 1, at * 3))
        assertTrue(dao.commitOwnership("g", "o", "a", false, 1, at + 1))
    }

    @Test fun currentOwnerStaleAdminRoleDoesNotCountAsAnIndependentAdmin() = runBlocking {
        rows["o"] = rows.getValue("o").copy(role = GroupRole.ADMIN)
        rows["a"] = rows.getValue("a").copy(isBanned = true)
        val now = GroupOwnership.MEMBER_SILENCE_MS + 2L

        assertTrue(dao.commitOwnership("g", "o", "m", false, 1L, now))
        assertEquals("m", group.ownerId)
        assertEquals(GroupRole.OWNER, rows.getValue("m").role)
    }

    @Test fun replacementClaimUsesExpectedOwnerAndRechecksItsSilence() = runBlocking {
        group = group.copy(ownerId = "z")
        rows["o"] = rows.getValue("o").copy(role = GroupRole.ADMIN)
        rows["z"] = GroupMemberEntity("g", "z", role = GroupRole.OWNER)
        val now = GroupOwnership.ADMIN_SILENCE_MS + 100L

        assertFalse(dao.commitOwnership("g", "wrong-owner", "a", false, 1L, now))
        assertFalse(dao.commitOwnership("g", "z", "a", false, 100L, now))
        assertTrue(dao.commitOwnership("g", "z", "a", false, 99L, now))
        assertEquals("a", group.ownerId)
        assertEquals(GroupRole.OWNER, rows.getValue("a").role)
    }

    @Test fun lowerCompetingClaimRechecksTheCurrentlyRecordedOwnerAndRelaysOnCommit() = runBlocking {
        group = group.copy(ownerId = "z")
        rows["o"] = rows.getValue("o").copy(role = GroupRole.ADMIN)
        rows["z"] = GroupMemberEntity("g", "z", role = GroupRole.OWNER)
        val now = GroupOwnership.ADMIN_SILENCE_MS + 101L
        val checkedOwners = mutableListOf<String>()
        val relayed = mutableListOf<String>()
        val packet = GroupWire.Packet.OwnerClaim(
            groupId = "g", newOwnerId = "a", previousOwnerId = "o", atMs = now, voluntary = false,
        )

        handleGroupOwnerClaim(
            groupDao = dao,
            senderId = "a",
            packet = packet,
            myId = { "m" },
            ownerLastSeen = { nodeId -> checkedOwners += nodeId; if (nodeId == "z") 100L else 1L },
            clock = { now },
            relayClaim = { _, envelope -> relayed += envelope },
            publishRoster = { error("only the new owner publishes its roster") },
        )

        assertEquals(listOf("z"), checkedOwners)
        assertEquals("a", group.ownerId)
        assertEquals(1, relayed.size)
        assertEquals(packet, (GroupWire.parse(relayed.single()) as GroupWire.Packet.OwnerClaim))
    }

    @Test fun memberRosterCannotRewriteRolesOrMasks() = runBlocking {
        group = group.copy(isChannel = true)
        rows["stale-owner"] = GroupMemberEntity("g", "stale-owner", role = GroupRole.OWNER)
        val before = rows.toMap()
        dao.mergeAuthorizedRoster("g", "m", listOf(
            GroupWire.RosterEntry("m", "", GroupRole.OWNER),
            GroupWire.RosterEntry("o", "", GroupRole.MEMBER),
            GroupWire.RosterEntry("stale-owner", "", GroupRole.MEMBER),
            GroupWire.RosterEntry("a", "Чужое имя", GroupRole.MEMBER),
            GroupWire.RosterEntry("m", "", GroupRole.ADMIN, GroupPermissions.Admin.ALL),
        ), 1)
        assertEquals(before, rows)
    }

    @Test fun explicitRevocationAndDemotionSurviveLegacyRows() = runBlocking {
        val explicitZero = GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG
        val entry = GroupWire.RosterEntry("a", "", GroupRole.ADMIN, explicitZero)
        dao.mergeAuthorizedRoster("g", "o", listOf(entry), 1)
        assertEquals(explicitZero, rows.getValue("a").permissions)
        assertFalse(GroupPermissions.canModerateMessages(GroupRole.ADMIN, rows.getValue("a").permissions))
        dao.mergeAuthorizedRoster("g", "o", listOf(entry.copy(adminMask = null)), 2)
        assertEquals(explicitZero, rows.getValue("a").permissions)
        assertFalse(GroupPermissions.canModerateMessages(GroupRole.ADMIN, rows.getValue("a").permissions))
        dao.mergeAuthorizedRoster("g", "o", listOf(entry.copy(role = GroupRole.MEMBER, adminMask = 0L)), 3)
        assertEquals(GroupRole.MEMBER, rows.getValue("a").role)
        assertEquals(0L, rows.getValue("a").permissions)
    }

    @Test fun legacyZeroAdminMaskDoesNotGrantMessageModeration() = runBlocking {
        assertTrue(dao.mergeAuthorizedRoster("g", "o", listOf(
            GroupWire.RosterEntry("a", "", GroupRole.ADMIN, 0L),
        ), 1))
        assertEquals(0L, rows.getValue("a").permissions)
        assertFalse(GroupPermissions.canModerateMessages(GroupRole.ADMIN, rows.getValue("a").permissions))
    }

    @Test fun delegatedRosterCannotCreateUnknownMembershipFromRolePacket() = runBlocking {
        rows["a"] = rows.getValue("a").copy(permissions = GroupPermissions.Admin.ADD_ADMINS)
        assertFalse(dao.mergeAuthorizedRoster("g", "a", listOf(
            GroupWire.RosterEntry("unknown", "Unknown", GroupRole.ADMIN, GroupPermissions.Admin.ADD_ADMINS),
        ), 1))
        assertFalse(dao.mergeAuthorizedRoster("g", "a", listOf(
            GroupWire.RosterEntry("unknown", "Unknown", GroupRole.MEMBER, 0L),
        ), 2))
        assertFalse(rows.containsKey("unknown"))
    }

    @Test fun explicitAdminZeroSurvivesLegacyRosterWithoutGrantingModeration() = runBlocking {
        assertTrue(dao.editAdmin("g", "o", "a", null, 0L, null, false))
        val explicitZero = GroupPermissions.storedAdminMask(0L)
        assertEquals(explicitZero, rows.getValue("a").permissions)
        assertFalse(GroupPermissions.canModerateMessages(GroupRole.ADMIN, rows.getValue("a").permissions))

        dao.mergeAuthorizedRoster("g", "o", listOf(
            GroupWire.RosterEntry("a", "Анна", GroupRole.ADMIN),
        ), 1)
        assertEquals(explicitZero, rows.getValue("a").permissions)
        assertFalse(GroupPermissions.canModerateMessages(GroupRole.ADMIN, rows.getValue("a").permissions))
    }

    @Test fun delegatedRosterCannotGrantPermissionsOutsideActorsCeiling() = runBlocking {
        val ceiling = GroupPermissions.Admin.ADD_ADMINS or GroupPermissions.Admin.CHANGE_INFO
        rows["a"] = rows.getValue("a").copy(permissions = ceiling)
        assertTrue(dao.mergeAuthorizedRoster("g", "a", listOf(
            GroupWire.RosterEntry("m", "Участник", GroupRole.ADMIN, GroupPermissions.Admin.ADD_ADMINS),
        ), 1))
        assertEquals(GroupPermissions.Admin.ADD_ADMINS, rows.getValue("m").permissions)
        assertFalse(dao.mergeAuthorizedRoster("g", "a", listOf(
            GroupWire.RosterEntry("m", "Участник", GroupRole.ADMIN, GroupPermissions.Admin.BAN_USERS),
        ), 2))
        assertEquals(GroupPermissions.Admin.ADD_ADMINS, rows.getValue("m").permissions)
    }

    @Test fun unblockRequiresARealBanAndDeletesMembershipWithoutRestoringPermissions() = runBlocking {
        assertFalse(dao.changeBlock("g", "o", "m", false, 1))
        assertTrue(rows.containsKey("m"))
        assertTrue(dao.changeBlock("g", "o", "m", true, 2))
        assertTrue(rows.getValue("m").isBanned)
        assertTrue(dao.changeBlock("g", "o", "m", false, 3))
        assertFalse(rows.containsKey("m"))
        assertFalse(blockMutations.getValue("m").banned)
        val added = GroupPermissions.Admin.BAN_USERS or GroupPermissions.Admin.DELETE_MESSAGES
        for (flag in listOf(GroupPermissions.Admin.BAN_USERS, GroupPermissions.Admin.DELETE_MESSAGES)) {
            assertTrue(dao.editAdmin("g", "o", "a", null, null, flag, true))
        }
        assertEquals(GroupPermissions.Admin.DEFAULT or added, rows.getValue("a").permissions)
    }

    @Test fun incomingVersionedUnbanRequiresAuthenticatedAuthorizedAdmin() = runBlocking {
        rows["a"] = rows.getValue("a").copy(permissions = GroupPermissions.Admin.BAN_USERS)
        rows["m"] = rows.getValue("m").copy(isBanned = true)
        val packet = GroupWire.Packet.BlockMutation("g", "m", banned = false, eventAtMs = 200L)
        assertFalse(applyIncomingGroupBlockMutation(dao, "m", packet, "observer"))
        assertTrue(rows.getValue("m").isBanned)

        assertTrue(applyIncomingGroupBlockMutation(dao, "a", packet, "observer"))
        assertFalse(rows.containsKey("m"))
        assertFalse(blockMutations.getValue("m").banned)
    }

    @Test fun versionedUnbanClearsBanButNeverRejoinsOrRestoresStaleRights() = runBlocking {
        assertTrue(dao.changeBlock("g", "o", "m", true, 100L))
        assertEquals(100L, blockMutations.getValue("m").eventAtMs)
        assertTrue(dao.applyBlockMutation("g", "o", "m", false, 200L, "observer"))
        assertFalse(rows.containsKey("m"))
        assertEquals(false, blockMutations.getValue("m").banned)

        // A delayed legacy kick at version zero cannot undo the newer unban.
        assertFalse(dao.applyBlockMutation("g", "o", "m", true, 0L, "observer"))
        assertFalse(rows.containsKey("m"))

        // A later independent admission starts with ordinary member rights.
        rows["m"] = GroupMemberEntity("g", "m", role = GroupRole.MEMBER, permissions = 0L)
        assertFalse(dao.applyBlockMutation("g", "o", "m", true, 100L, "observer"))
        assertFalse(rows.getValue("m").isBanned)
        assertEquals(0L, rows.getValue("m").permissions)
    }

    @Test fun directUnbanNoticeCanClearLeftDeviceWithoutRejoiningIt() = runBlocking {
        group = group.copy(isLeft = true)
        rows.remove("m")
        blockMutations["m"] = GroupBlockMutationEntity("g", "m", 100L, "o", true)
        assertTrue(dao.applyBlockMutation("g", "o", "m", false, 101L, "m"))
        assertTrue(group.isLeft)
        assertFalse(rows.containsKey("m"))
        assertFalse(blockMutations.getValue("m").banned)
    }

    @Test fun bannedActorCannotChangeGroupMemberPermissionsAtDaoBoundary() = runBlocking {
        assertFalse(dao.changeGroupMemberPermissions("g", "m", GroupPermissions.Member.ALL))
        assertEquals(0L, group.memberPermissions)

        rows["a"] = rows.getValue("a").copy(isBanned = true)
        assertFalse(dao.changeGroupMemberPermissions("g", "a", GroupPermissions.Member.ALL))
        assertEquals(0L, group.memberPermissions)

        rows["a"] = rows.getValue("a").copy(isBanned = false, permissions = GroupPermissions.Admin.CHANGE_INFO)
        assertTrue(dao.changeGroupMemberPermissions("g", "a", GroupPermissions.Member.ALL))
        assertEquals(GroupPermissions.Member.ALL, group.memberPermissions)
    }

    @Test fun groupPolicyStoresExplicitZeroAndRejectsUnknownBits() = runBlocking {
        rows["a"] = rows.getValue("a").copy(isBanned = false, permissions = GroupPermissions.Admin.CHANGE_INFO)
        assertTrue(dao.changeGroupMemberPermissions("g", "a", 0L))
        assertEquals(GroupPermissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG, group.memberPermissions)
        assertEquals(0L, GroupPermissions.decodedGroupMemberMask(group.memberPermissions))
        assertFalse(dao.changeGroupMemberPermissions("g", "a", 1L shl 40))
        assertEquals(GroupPermissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG, group.memberPermissions)
        assertTrue(dao.changeGroupMemberPermissions("g", "a", GroupPermissions.Member.SEND_MESSAGES))
        assertEquals(GroupPermissions.Member.SEND_MESSAGES, group.memberPermissions)
    }

    @Test fun groupPolicyFlagChangesUseCurrentMaskAndValidateAuthority() = runBlocking {
        rows["a"] = rows.getValue("a").copy(permissions = GroupPermissions.Admin.CHANGE_INFO)
        val first = GroupPermissions.Member.SEND_MESSAGES
        val second = GroupPermissions.Member.SEND_MEDIA
        group = group.copy(memberPermissions = GroupPermissions.storedGroupMemberMask(0L))
        assertTrue(dao.changeGroupMemberPermissionFlag("g", "a", first, true))
        assertTrue(dao.changeGroupMemberPermissionFlag("g", "a", second, true))
        assertEquals(first or second, GroupPermissions.decodedGroupMemberMask(group.memberPermissions))
        assertFalse(dao.changeGroupMemberPermissionFlag("g", "a", first or second, false))
        assertFalse(dao.changeGroupMemberPermissionFlag("g", "a", 0L, false))
        assertFalse(dao.changeGroupMemberPermissionFlag("g", "a", 1L shl 40, false))
        rows["a"] = rows.getValue("a").copy(isBanned = true)
        assertFalse(dao.changeGroupMemberPermissionFlag("g", "a", first, false))
        assertEquals(first or second, GroupPermissions.decodedGroupMemberMask(group.memberPermissions))
    }

    @Test fun localAdminEditCannotExceedDelegatorsCeiling() = runBlocking {
        val ceiling = GroupPermissions.Admin.ADD_ADMINS or GroupPermissions.Admin.CHANGE_INFO
        rows["a"] = rows.getValue("a").copy(permissions = ceiling)
        assertTrue(dao.editAdmin("g", "a", "m", true, null, null, false))
        assertEquals(GroupRole.ADMIN, rows.getValue("m").role)
        assertEquals(GroupPermissions.Admin.CHANGE_INFO, rows.getValue("m").permissions)

        assertFalse(dao.editAdmin("g", "a", "m", null, GroupPermissions.Admin.BAN_USERS, null, false))
        assertFalse(dao.editAdmin("g", "a", "m", null, null, GroupPermissions.Admin.BAN_USERS, true))
        rows["future"] = GroupMemberEntity("g", "future", role = "FUTURE_ROLE")
        assertFalse(dao.editAdmin("g", "a", "future", true, null, null, false))
        assertEquals("FUTURE_ROLE", rows.getValue("future").role)
        assertEquals(GroupPermissions.Admin.CHANGE_INFO, rows.getValue("m").permissions)
    }

    @Test fun messageModerationCannotBlockOrRestrictAtDaoBoundary() = runBlocking {
        rows["a"] = rows.getValue("a").copy(permissions = GroupPermissions.Admin.DELETE_MESSAGES)
        val readOnly = GroupPermissions.packIndividualMemberMask(0L)
        assertFalse(dao.changeBlock("g", "a", "m", true, 1))
        assertFalse(dao.changeRestriction("g", "a", "m", readOnly))
        assertFalse(dao.receiveKick("g", "a", "m"))
        assertFalse(rows.getValue("m").isBanned)
        assertEquals(0L, rows.getValue("m").permissions)

        rows["a"] = rows.getValue("a").copy(permissions = GroupPermissions.Admin.BAN_USERS)
        assertFalse(dao.changeBlock("g", "a", "unknown", true, 2))
        assertFalse(dao.changeRestriction("g", "a", "unknown", readOnly))
        rows["future"] = GroupMemberEntity("g", "future", role = "FUTURE_ROLE")
        assertFalse(dao.changeBlock("g", "a", "future", true, 2))
        assertFalse(rows.getValue("future").isBanned)
        assertFalse(dao.changeRestriction("g", "a", "future", readOnly))
        assertFalse(dao.changeRestriction("g", "o", "a", readOnly))
        assertTrue(dao.changeBlock("g", "a", "m", true, 2))
        assertTrue(rows.getValue("m").isBanned)
        rows["m"] = rows.getValue("m").copy(isBanned = false)
        assertTrue(dao.changeRestriction("g", "a", "m", readOnly))
        assertEquals(readOnly, rows.getValue("m").permissions)
    }

    @Test fun recordedOwnerKickWorksBeforeItsRosterRowArrives() = runBlocking {
        rows.remove("o")
        assertTrue(dao.receiveKick("g", "o", "m"))
        assertFalse(rows.containsKey("m"))
        assertTrue(group.isLeft)
    }

    @Test fun kickNeedsBanPermissionAndCannotRemoveOwner() = runBlocking {
        assertFalse(dao.receiveKick("g", "a", "m"))
        assertFalse(dao.receiveKick("g", "a", "o"))
        rows["a"] = rows.getValue("a").copy(permissions = GroupPermissions.Admin.BAN_USERS)
        assertTrue(dao.receiveKick("g", "a", "m"))
        assertFalse(rows.containsKey("m"))
        assertTrue(group.isLeft)
    }

    @Test fun propagatedKickRecordsTheBanOnOtherActiveCopies() = runBlocking {
        val kick = GroupWire.Packet.Kick("g", "m")
        assertFalse(applyIncomingGroupKick(dao, "a", kick, "observer"))
        assertFalse(rows.getValue("m").isBanned)

        rows["a"] = rows.getValue("a").copy(permissions = GroupPermissions.Admin.BAN_USERS)
        assertTrue(applyIncomingGroupKick(dao, "a", kick, "observer"))
        assertTrue(rows.getValue("m").isBanned)
        assertFalse(group.isLeft)
        assertTrue(rows.containsKey("o"))
    }
}
