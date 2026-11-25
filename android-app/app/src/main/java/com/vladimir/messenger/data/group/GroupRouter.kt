package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.avatavideo.AvatarVideoCoordinator
import com.vladimir.messenger.data.avatavideo.AvatarVideoWire
import com.vladimir.messenger.data.contactreset.ContactResetCoordinator
import com.vladimir.messenger.data.contactreset.ContactResetWire
import com.vladimir.messenger.data.diagnostics.ingressStage
import com.vladimir.messenger.data.diagnostics.ingressStageSuspend
import com.vladimir.messenger.data.security.DeviceIdentityCoordinator
import com.vladimir.messenger.data.security.DeviceProfileAnchor

/**
 * Приём групповых событий из общего потока сообщений.
 *
 * Подключается в CoreServerService.handleEvent сразу после роутера файловых
 * пакетов и ДО авто-создания контакта: иначе каждый групповой конверт
 * превратился бы в личный чат с отправителем.
 *
 * Возвращает true, если текст оказался групповым пакетом и обработан — даже
 * когда разобрать его не удалось. Битый конверт намеренно поглощается, чтобы
 * мусор не попадал в историю чата как обычное сообщение.
 */
class GroupRouter(
    private val repository: GroupRepository,
    private val contactReset: ContactResetCoordinator,
    private val avatarVideos: AvatarVideoCoordinator,
    private val deviceIdentities: DeviceIdentityCoordinator? = null,
) {

    suspend fun routeIncoming(
        senderId: String,
        chatId: String,
        messageId: String,
        text: String,
    ): Boolean {
        // Подшаги названы отдельными метками: в отчёте CUBOT KINGKONG 9
        // (2026-11-25 03:15) `msg_group` стоил 236 мс на кадр — 43 % всего
        // времени событий ядра, — и по общему таймеру было не видно, что из
        // этого служебные конверты (видеоаватары и прочее), а что запись в
        // базу. Сумма подшагов и есть `msg_group`.
        if (ingressStage("grp_reset") { ContactResetWire.isPacket(text) }) {
            return ingressStage("grp_reset_apply") { contactReset.receive(senderId, text) }
        }
        // Видеоаватары собеседников тем же конвертом APUGRP1|: свой вид
        // разбирается здесь, а старые клиенты глотают его как неразобранный
        // групповой пакет и не показывают служебный текст в чате.
        if (ingressStage("grp_avv") { AvatarVideoWire.isPacket(text) }) {
            return ingressStage("grp_avv_apply") { avatarVideos.receive(senderId, text) }
        }
        if (ingressStage("grp_profile") { DeviceProfileAnchor.Wire.isPacket(text) }) {
            return ingressStage("grp_profile_apply") { deviceIdentities?.receive(senderId, text) ?: true }
        }
        if (!ingressStage("grp_kind") { GroupWire.isGroupPacket(text) }) return false

        val packet = ingressStage("grp_parse") { GroupWire.parse(text) }
        if (packet == null) {
            Log.w(TAG, "group packet from $senderId is malformed, dropped")
            return true
        }

        return try {
            ingressStageSuspend("grp_handle") {
                repository.handleIncoming(senderId, packet, messageId)
                repository.noteIncomingCorrespondent(senderId, packet)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "group packet handling failed from $senderId: ${e.message}")
            true
        }
    }

    private companion object {
        const val TAG = "GroupRouter"
    }
}
