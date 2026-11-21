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

    suspend fun classify(database: AppDatabase, messageId: String): String {
        val serviceFrame = isServiceFrame(messageId)
        val target = database.messageDao().getMessageById(messageId)
        return when {
            serviceFrame && (target == null || !target.isFromMe) -> SERVICE
            target == null -> UNKNOWN
            !target.isFromMe -> NOT_MINE
            target.status in WAITING -> MATCHED
            else -> TERMINAL
        }
    }

    /** Классифицировать и сразу записать в счётчики отчёта. */
    suspend fun classifyAndCount(database: AppDatabase, messageId: String): String =
        classify(database, messageId).also { TransferDiagnostics.noteDeliveryAckTarget(it) }
}
