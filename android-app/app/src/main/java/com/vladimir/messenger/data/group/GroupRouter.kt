package com.vladimir.messenger.data.group

import android.util.Log
import kotlinx.coroutines.CancellationException
import com.vladimir.messenger.data.avatavideo.AvatarVideoCoordinator
import com.vladimir.messenger.data.avatavideo.AvatarVideoWire
import com.vladimir.messenger.data.contactreset.ContactResetCoordinator
import com.vladimir.messenger.data.contactreset.ContactResetWire
import com.vladimir.messenger.data.diagnostics.ingressStage
import com.vladimir.messenger.data.diagnostics.ingressStageSuspend
import com.vladimir.messenger.data.security.DeviceIdentityCoordinator
import com.vladimir.messenger.data.security.DeviceProfileAnchor

internal fun hasVerifiedGroupSenderIdentity(
    senderAuthenticated: Boolean,
    pairedMirrorSourceAuthenticated: Boolean = false,
): Boolean = senderAuthenticated || pairedMirrorSourceAuthenticated

internal fun shouldApplyEarlyAvatarVideoControl(
    senderAuthenticated: Boolean,
    pairedMirrorSourceAuthenticated: Boolean = false,
): Boolean = hasVerifiedGroupSenderIdentity(senderAuthenticated, pairedMirrorSourceAuthenticated)

internal fun shouldApplyEarlyDeviceProfileControl(
    text: String,
    senderAuthenticated: Boolean,
    pairedMirrorSourceAuthenticated: Boolean = false,
): Boolean = !DeviceProfileAnchor.Wire.requiresAuthenticatedTransport(text) ||
    hasVerifiedGroupSenderIdentity(senderAuthenticated, pairedMirrorSourceAuthenticated)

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
    /** Задача 84: кадры рангов; null - старые вызовы без фабрки (тесты). */
    private val rankIngress: GroupRankIngress? = null,
) {

    suspend fun routeIncoming(
        senderId: String,
        chatId: String,
        messageId: String,
        text: String,
        /** True only after cryptographic sender binding verification, not from transport fields. */
        senderAuthenticated: Boolean = false,
        /** The exact control was forwarded by a cryptographically verified paired APU device. */
        pairedMirrorSourceAuthenticated: Boolean = false,
    ): Boolean {
        // Подшаги названы отдельными метками: в отчёте CUBOT KINGKONG 9
        // (2026-11-25 03:15) `msg_group` стоил 236 мс на кадр — 43 % всего
        // времени событий ядра, — и по общему таймеру было не видно, что из
        // этого служебные конверты (видеоаватары и прочее), а что запись в
        // базу. Сумма подшагов и есть `msg_group`.
        if (ingressStage("grp_reset") { ContactResetWire.isPacket(text) }) {
            // ContactReset authenticates inside the payload: its short-lived signed referral token
            // must name senderId and its exchange binding is pinned before a contact is restored.
            return ingressStage("grp_reset_apply") { contactReset.receive(senderId, text) }
        }
        // Видеоаватары собеседников тем же конвертом APUGRP1|: свой вид
        // разбирается здесь, а старые клиенты глотают его как неразобранный
        // групповой пакет и не показывают служебный текст в чате.
        if (ingressStage("grp_avv") { AvatarVideoWire.isPacket(text) }) {
            if (!shouldApplyEarlyAvatarVideoControl(senderAuthenticated, pairedMirrorSourceAuthenticated)) {
                Log.w(TAG, "video avatar control without verified sender identity dropped sender=$senderId")
                return true
            }
            return ingressStage("grp_avv_apply") { avatarVideos.receive(senderId, text) }
        }
        if (ingressStage("grp_profile") { DeviceProfileAnchor.Wire.isPacket(text) }) {
            val verifiedIdentity = hasVerifiedGroupSenderIdentity(
                senderAuthenticated,
                pairedMirrorSourceAuthenticated,
            )
            if (!shouldApplyEarlyDeviceProfileControl(text, senderAuthenticated, pairedMirrorSourceAuthenticated)) {
                Log.w(TAG, "device profile bind without verified sender identity dropped sender=$senderId")
                return true
            }
            // Replace packets also require the old owner's pinned device anchor inside the handler;
            // the first-bind TOFU pin above is the case that cannot trust a self-signature alone.
            return ingressStage("grp_profile_apply") {
                deviceIdentities?.receive(senderId, text, senderAuthenticated = verifiedIdentity) ?: true
            }
        }
        // Задача 84: ранги и доступ тем по рангу своим видом, до общего
        // разбора (как видеоаватары). Своя проверка прав — в самом ингрессе.
        if (ingressStage("grp_rank") { GroupRankWire.isPacket(text) }) {
            if (!hasVerifiedGroupSenderIdentity(senderAuthenticated, pairedMirrorSourceAuthenticated)) {
                Log.w(TAG, "rank control without verified sender identity dropped sender=$senderId")
                return true
            }
            return ingressStage("grp_rank_apply") { rankIngress?.receive(senderId, text) ?: true }
        }
        if (!ingressStage("grp_kind") { GroupWire.isGroupPacket(text) }) return false

        val packet = ingressStage("grp_parse") { GroupWire.parse(text) }
        if (packet == null) {
            Log.w(TAG, "group packet from $senderId is malformed, dropped")
            return true
        }
        // Group permissions (owner/admin/member) are keyed by senderId, which
        // the legacy transport carries as a self-asserted routing field. Never
        // let that field authorize a group operation unless the outer sealed
        // envelope was opened and its signed identity binding matched senderId,
        // or the authenticated paired device forwarded this already-accepted frame.
        // Consume without dispatch so unauthenticated legacy frames cannot fall
        // through and appear as ordinary chat text.
        if (!hasVerifiedGroupSenderIdentity(senderAuthenticated, pairedMirrorSourceAuthenticated)) {
            Log.w(TAG, "group packet without verified sender identity dropped sender=$senderId")
            return true
        }

        // Повтор того же кадра не должен снова стоить секунду.
        //
        // Отчёт CUBOT KINGKONG X (2026-11-25 09:01, v11.74.569, 28 мин 52 с):
        // `grp_handle` — 1 610 905 мс на 1 360 вызовов, то есть 1,2 с на кадр,
        // при 14 новых сообщениях за сессию. Очередь событий ядра при этом
        // стояла на 1 033 — настоящая переписка ждала в ней за повторами
        // служебных кадров. Брокер и пересылка выдают один и тот же кадр
        // повторно (подписка `p2pm2/#`, повтор публикации, досылка через
        // несколько путей), и каждый повтор заново шёл в базу и будил push
        // соседей.
        //
        // Отчёт владельца 2026-12-25 14:12 (тот же телефон, v11.74.627, сессия
        // 41 с): `grp_handle` снова 12 525 мс на 48 вызовов при ОДНОМ показанном
        // входящем сообщении. Прежняя защита не срабатывала по двум причинам,
        // и обе закрыты теперь в [GroupFrameDedupe]:
        //   * ключ запоминался ПОСЛЕ разбора, поэтому вторая копия того же кадра
        //     успевала пройти проверку, пока первая ещё разбиралась (до 4 088 мс
        //     в этом отчёте), — теперь ключ бронируется ДО разбора;
        //   * у состава группы нет id в конверте, и пересланный обратно состав
        //     приходил с новым транспортным id, то есть не опознавался никогда, —
        //     теперь состав опознаётся по отпечатку содержимого.
        //
        // Сообщения это не затрагивает: сообщение по-прежнему опознаётся только
        // по своему id, и два одинаковых по тексту сообщения дойдут оба.
        //
        // Повтор по-прежнему считается «поглощённым» (true): вызывающий отправит
        // подтверждение, и отправитель перестанет повторять.
        val dedupeKey = GroupFrameDedupe.key(senderId, packet, messageId)
        if (!reservations.claim(dedupeKey)) return true

        return try {
            // Разбит надвое, чтобы следующий отчёт показал, что именно съедает
            // секунды: запись в базу (`grp_db`) или пробуждение собеседника
            // (`grp_wake`). Раньше обе половины шли одной меткой `grp_handle`.
            ingressStageSuspend("grp_db") {
                repository.handleIncoming(senderId, packet, messageId)
            }
            ingressStageSuspend("grp_wake") {
                repository.noteIncomingCorrespondent(senderId, packet)
            }
            true
        } catch (cancelled: CancellationException) {
            reservations.release(dedupeKey)
            throw cancelled
        } catch (e: Exception) {
            // Разбор не удался — снимаем бронь, иначе следующая копия кадра
            // уже никогда не была бы обработана.
            // Returning true would make the caller ACK a failed operation.
            // Propagate so it is consumed without ACK and can be retried.
            reservations.release(dedupeKey)
            Log.w(TAG, "group packet handling failed; ACK withheld", e)
            throw e
        }
    }

    /**
     * Бронь недавно обработанных кадров: ограниченный набор с вытеснением
     * самого старого. Память под него — доли килобайта, и он не переживает
     * перезапуск процесса (после него первая копия просто разберётся обычным
     * путём).
     */
    private val reservations = GroupFrameReservations(MAX_HANDLED_KEYS)

    private companion object {
        const val TAG = "GroupRouter"
        /** Сколько кадров помним как обработанные. 512 — это ~8 минут потока. */
        const val MAX_HANDLED_KEYS = 512
    }
}
