package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Владелец в группе ровно один: метка OWNER живёт только у строки из
 * ownerId. Владелец 2026-12-22: «server67 передал права владельца server1,
 * но в группе отмечается два владельца» - устаревшая OWNER-метка бывшего
 * владельца не переживает ни передачу, ни очередное слияние roster.
 */
class GroupOwnershipInvariantsTest {

    private var group = GroupEntity("g", "Клан", ownerId = "o")
    private val rows = linkedMapOf(
        "o" to GroupMemberEntity("g", "o", role = GroupRole.OWNER),
        "n" to GroupMemberEntity("g", "n", displayName = "Server1", role = GroupRole.ADMIN,
            permissions = GroupPermissions.Admin.ALL),
    )

    private val dao = Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { proxy, method, args ->
        when (method.name) {
            "getGroupById" -> group
            "getMember" -> rows[args[1] as String]
            "getAdmins" -> rows.values.filter { !it.isBanned && GroupRole.isAdminOrOwner(it.role) }
            "updateMemberRole" -> {
                val id = args[1] as String
                rows[id]?.let { rows[id] = it.copy(role = args[2] as String, permissions = args[3] as Long) }
                Unit
            }
            "updateMemberRank" -> {
                val id = args[1] as String
                rows[id]?.let { rows[id] = it.copy(rank = args[2] as Int) }
                Unit
            }
            "updateGroupOwner" -> { group = group.copy(ownerId = args[1] as String); Unit }
            "insertMember" -> { val row = args[0] as GroupMemberEntity; rows[row.nodeId] = row; Unit }
            else -> {
                val impl = Class.forName(GroupDao::class.java.name + "\$DefaultImpls")
                impl.getMethod(method.name, GroupDao::class.java, *method.parameterTypes).invoke(null, proxy, *args)
            }
        }
    } as GroupDao

    @Test
    fun `передача владения оставляет одного владельца`() = runBlocking {
        assertTrue(dao.commitOwnership("g", previous = "o", next = "n", voluntary = true, lastSeen = null, now = 1000))
        assertEquals("n", group.ownerId)
        assertEquals(GroupRole.OWNER, rows.getValue("n").role)
        assertEquals(GroupOwnership.FORMER_OWNER_ROLE, rows.getValue("o").role)
        assertEquals(GroupPermissions.Admin.ALL, rows.getValue("o").permissions)
    }

    @Test
    fun `нормализация убирает чужую OWNER-метку`() = runBlocking {
        rows["s"] = GroupMemberEntity("g", "s", displayName = "Server67", role = GroupRole.OWNER)
        dao.normalizeOwnerRows("g", "o")
        assertEquals(GroupRole.OWNER, rows.getValue("o").role)
        // Задача 85: владелец всегда с рангом 5 (дефолт строки теперь 1).
        assertEquals(5, rows.getValue("o").rank)
        assertEquals(GroupOwnership.FORMER_OWNER_ROLE, rows.getValue("s").role)
        assertEquals(GroupPermissions.Admin.ALL, rows.getValue("s").permissions)
    }

    @Test
    fun `слияние roster чинит двойника бывшего владельца`() = runBlocking {
        rows["s"] = GroupMemberEntity("g", "s", displayName = "Server67", role = GroupRole.OWNER)
        // Roster от нового владельца: строка бывшего приходит с ролью ADMIN.
        dao.mergeAuthorizedRoster(
            "g", "o",
            listOf(
                GroupWire.RosterEntry("o", "SERVER1", GroupRole.OWNER),
                GroupWire.RosterEntry("s", "Server67", GroupRole.ADMIN),
            ),
            now = 2000,
        )
        assertEquals(GroupRole.OWNER, rows.getValue("o").role)
        assertEquals(GroupOwnership.FORMER_OWNER_ROLE, rows.getValue("s").role)
    }

    @Test
    fun `даже roster с устаревшей OWNER-меткой не даёт двух владельцев`() = runBlocking {
        rows["s"] = GroupMemberEntity("g", "s", displayName = "Server67", role = GroupRole.OWNER)
        // Участник с устаревшей таблицей пересылает роль OWNER бывшему.
        dao.mergeAuthorizedRoster(
            "g", "n",
            listOf(GroupWire.RosterEntry("s", "Server67", GroupRole.OWNER)),
            now = 3000,
        )
        assertEquals(GroupRole.OWNER, rows.getValue("o").role)
        assertEquals(GroupOwnership.FORMER_OWNER_ROLE, rows.getValue("s").role)
    }
}
