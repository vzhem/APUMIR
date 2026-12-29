package com.vladimir.messenger.data.repository

import android.util.Log
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.entity.MessageEntity
import com.vladimir.messenger.data.textcolor.TextColorWire
import com.vladimir.messenger.domain.model.MessageChannel
import com.vladimir.messenger.domain.model.MessageStatus
import kotlinx.coroutines.CancellationException

/**
 * Room-backed, bounded fair scan of PENDING and phone-owned QUEUED_OFFLINE messages.
 *
 * A row in this queue has already failed at least once, so the correspondent is
 * the exact case the push wake exists for. The wake is requested per retry and
 * bounded inside push (a minute per peer in-process, ten minutes per accepted
 * request), so a stuck message cannot become a stream of provider calls.
 */
internal class QueuedOutboxPump(
    private val messages: MessageDao,
    private val chats: ChatDao,
    private val send: suspend (String, String, String, String) -> Boolean?,
) {
    // Настенный бюджет одного цикла: попытка отправки может ждать транспорт
    // секундами, и цикл из четырёх таких попыток на @server7 (v11.74.642)
    // держал насос до 8140 мс. Бюджет режет только МЕЖДУ попытками: начатая
    // отправка доводится, остальные ждут следующего цикла (ритм его ускоряет,
    // пока очередь не пуста).
    private val scan = FairOutboxScan<MessageEntity>(wallBudgetMs = CYCLE_WALL_BUDGET_MS)

    suspend fun pump(pageSize: Int): OutboxProgress = scan.run(
        pageSize = pageSize,
        countAtStart = { messages.countPendingOutgoing() },
        load = { position, size ->
            val page = if (position == null) messages.getRetryableOutgoingMessages(size)
                else messages.getRetryableOutgoingMessagesAfter(position.timestamp, position.id, size)
            page.map { row ->
                OutboxCandidate(OutboxPosition(row.timestamp, row.id), row.chatId, row)
            }
        },
        attempt = { snapshot ->
            try {
                // Pages can wait behind slow sends; an ACK, clear, or edit may
                // have changed this row since it was selected.
                val row = messages.getMessageById(snapshot.id)
                if (row == null || !row.isPersonalRetryBody() ||
                    row.status !in setOf(MessageStatus.PENDING.name, MessageStatus.QUEUED_OFFLINE.name)
                ) {
                    null
                } else {
                    val peer = OutboxRecipient.forMessage(row, chats.getChatById(row.chatId)?.contactId)
                    // Чёрный список: поставленное до блокировки не шлём — строка ждёт разблокировки.
                    if (!peer.startsWith("pk_") || com.vladimir.messenger.data.block.BlocklistStore.isBlocked(peer)) {
                        null
                    } else {
                        // Ask the other phone to come online before the retry: the
                        // transport accepts a publish nobody is subscribed to, so
                        // without a nudge this row can wait for hours.
                        com.vladimir.messenger.data.push.PushWakeHook.wakeIfMessageStale(peer, row.timestamp)
                        val delivered = send(
                            row.id, row.chatId, peer,
                            TextColorWire.wrap(row.content, row.textColor, row.senderNameColor),
                        )
                        if (delivered == true) {
                            // An ACK may have arrived while send was in progress.
                            messages.updateOutgoingRetryResult(row.id, MessageStatus.SENT.name, MessageChannel.LOCAL.name)
                        }
                        delivered
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("QueuedOutboxPump", "Queued message retry failed", error)
                false
            }
        },
    )

    private companion object {
        const val CYCLE_WALL_BUDGET_MS = 2_500L
    }
}
