package com.vladimir.messenger.data.receipt

import com.vladimir.messenger.data.diagnostics.TransferDiagnostics
import com.vladimir.messenger.data.local.AppDatabase
import com.vladimir.messenger.data.security.EphemeralControl

/**
 * Что означает квитанция доставки для ЭТОЙ базы.
 *
 * Зачем отдельный файл. Разбор стоял внутри `ChatRepository.markOutgoingMessageDelivered`
 * и молча считал служебные кадры (`eph1-…`, `push1-…`) «ACK без локальной
 * строки». Строки у такого кадра нет по устройству — он не сообщение, а
 * управляющий кадр, и квитанция о нём только снимает удержание резервной
 * копии. В отчёте `сервер1` (2026-11-21) таких «поломок доставки» набралось
 * 2060 при живой переписке: число выглядело как провал доставки, хотя
 * описывало нормальную работу.
 */
internal object DeliveryAckTarget {

    const val MATCHED = "matched"
    const val NOT_MINE = "not_mine"
    const val TERMINAL = "terminal"
    const val SERVICE = "service"
    const val FOREIGN_SERVICE = "foreign_service"
    const val UNKNOWN = "unknown"

    /** Статусы, из которых своя исходящая строка ещё может стать «доставлено». */
    private val WAITING = setOf(
        "PENDING",
        "QUEUED_OFFLINE",
        "SENT",
        "FAILED",
        "LOCAL_FILE",
        "FILE_EXPIRED",
    )

    /** Служебный кадр транспорта, а не сообщение переписки. */
    fun isServiceFrame(messageId: String): Boolean =
        EphemeralControl.isTransportId(messageId) || messageId.startsWith("push1-")

    /**
     * Разовые служебные кадры ядра: `ppres-<id>` (подсказка адреса) и
     * `pidreq-<узел>` (просьба прислать identity).
     *
     * Их НЕТ и не будет в очереди relay намеренно (`engine/core.rs`: «кадры,
     * которых нет в очереди по определению»), поэтому строки в переписке у них
     * нет по устройству. Квитанция на такой кадр — норма, а не потеря.
     */
    private fun isCoreControlFrame(messageId: String): Boolean =
        messageId.startsWith("ppres-") || messageId.startsWith("pidreq-")

    /**
     * Служебный кадр, у которого строки в переписке нет по устройству, —
     * и это не потеря.
     *
     * Отчёт CUBOT KINGKONG 9 (2026-12-05): `ACK без локальной строки=3475`
     * при трёх живых сообщениях. Разбор: ядро отдаёт `delivery_ack` на любой
     * `ack|…` из своего топика, а для `ppres-`/`pidreq-` строка не создаётся
     * никогда — кадр разовый. Раньше он падал в «ACK без локальной строки»,
     * и число читалось как массовая потеря переписки.
     */
    private fun isUnrowedServiceFrame(messageId: String, target: com.vladimir.messenger.data.local.entity.MessageEntity?): Boolean =
        (isCoreControlFrame(messageId) || isServiceFrame(messageId)) && target == null

    /** Служебный кадр, у которого есть чужая строка: решаем по строке, не по префиксу. */
    private fun isForeignServiceFrame(messageId: String, target: com.vladimir.messenger.data.local.entity.MessageEntity?): Boolean =
        isServiceFrame(messageId) && target != null && !target.isFromMe

    /**
     * Классификация без базы: чистая функция, чтобы её поведение на служебных
     * кадрах проверялось JVM-тестом, а не только на телефоне.
     */
    internal fun classify(
        messageId: String,
        target: com.vladimir.messenger.data.local.entity.MessageEntity?,
    ): String {
        val serviceFrame = isServiceFrame(messageId)
        return when {
            isUnrowedServiceFrame(messageId, target) -> SERVICE
            isForeignServiceFrame(messageId, target) -> FOREIGN_SERVICE
            serviceFrame -> SERVICE
            target == null -> UNKNOWN
            !target.isFromMe -> NOT_MINE
            target.status in WAITING -> MATCHED
            else -> TERMINAL
        }
    }

    suspend fun classify(database: AppDatabase, messageId: String): String =
        classify(messageId, database.messageDao().getMessageById(messageId))

    /** Классифицировать и сразу записать в счётчики отчёта. */
    suspend fun classifyAndCount(database: AppDatabase, messageId: String): String =
        classify(database, messageId).also { TransferDiagnostics.noteDeliveryAckTarget(it) }
}
