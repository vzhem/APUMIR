package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.entity.GroupEntity

private const val TAG = "GroupSettingsSnapshot"

/**
 * Срез настроек, которые новичок мог не услышать: медленный режим, SOS и
 * текст SOS. Адресат один; семантика совпадает с applyGroupSettings и
 * applySlowMode владельца (GroupModes), дефолты не шлются - новичок и так
 * начинает с них.
 *
 * Зачем: владелец 2026-12-22 - «новый участник группы видит красную кнопку
 * SOS, хотя она отключена и доступна только владельцу». Одноразовая рассылка
 * настроек из decideJoinRequest уходит ещё до durable-членства, и
 * handleSosSettings молча роняет такой пакет (getGroupById/getMember ещё
 * пусты). Запрос ростера приходит ПОСЛЕ acceptMyDecision->applyOwnJoin,
 * поэтому досылка снимка настроек из publishRoster чинит и гонку, и потерю.
 */
internal suspend fun deliverGroupSettingsSnapshot(
    groupId: String,
    group: GroupEntity,
    recipient: String,
    deliver: suspend (groupId: String, envelope: String, recipient: String) -> Unit,
) {
    if (group.slowModeSeconds > 0) {
        runCatching {
            deliver(groupId, GroupWire.buildSlowMode(groupId, group.slowModeSeconds), recipient)
        }.onFailure { Log.w(TAG, "slow-mode resend failed group=$groupId: ${it.message}") }
    }
    val sosCount = GroupSos.clampCount(group.sosMessageCount)
    val sosRole = GroupSos.normalizePressRole(group.sosPressRole)
    if (!group.sosEnabled || sosCount != GroupSos.DEFAULT_COUNT || sosRole != GroupSos.PRESS_ALL) {
        runCatching {
            deliver(groupId, GroupWire.buildSosSettings(groupId, group.sosEnabled, sosCount, sosRole), recipient)
        }.onFailure { Log.w(TAG, "sos-settings resend failed group=$groupId: ${it.message}") }
    }
    if (group.sosText.isNotBlank()) {
        runCatching {
            deliver(groupId, GroupWire.buildSosText(groupId, group.sosText), recipient)
        }.onFailure { Log.w(TAG, "sos-text resend failed group=$groupId: ${it.message}") }
    }
}
