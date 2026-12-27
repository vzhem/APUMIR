package com.vladimir.messenger.ui.screens.chat

import android.content.Context
import android.net.Uri
import android.util.Log
import com.vladimir.messenger.R
import com.vladimir.messenger.data.file.FileTransferRouter
import com.vladimir.messenger.data.file.OutgoingFilePreparationService
import com.vladimir.messenger.data.referral.ReferralRankStore
import com.vladimir.messenger.data.repository.ChatRepository
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Подготовка и постановка файлов личного чата в очередь отправки.
 *
 * Один файл — прежнее поведение тела `ChatDetailViewModel.onFileSelected`;
 * пачка из галереи — то же самое последовательно, с одним
 * `isPreparingFile` на всю пачку: иначе гварды одиночной отправки
 * отбрасывали бы файлы пачки, пока готовится предыдущий. Вынесено из VM
 * отдельным файлом из-за потолка строк VM.
 *
 * Гварды «можно ли отправлять» и «видео под замком» остаются в VM и
 * применяются до вызова [sendAll].
 */
class ChatFileBatchSender(
    private val appContext: Context,
    private val chatId: String,
    private val filePreparation: OutgoingFilePreparationService,
    private val chatRepository: ChatRepository,
    private val fileTransferRouter: FileTransferRouter,
    private val claimEngine: suspend () -> Unit,
    private val uiState: MutableStateFlow<ChatDetailUiState>,
) {
    suspend fun sendAll(uris: List<Uri>) {
        uiState.update { it.copy(isPreparingFile = true) }
        var targetRecipientId: String? = null
        try {
            // р245: с телефона-зеркала сначала забираем движок у активного.
            claimEngine()
            val chat = chatRepository.getChatById(chatId)
                ?: error(appContext.getString(R.string.cdv_chat_unavailable))
            val recipientId = chat.contactId
            targetRecipientId = recipientId
            check(recipientId.startsWith("pk_")) { appContext.getString(R.string.cdv_no_key) }
            for (uri in uris) {
                val messageId = UUID.randomUUID().toString()
                val prepared = filePreparation.prepare(
                    source = uri,
                    messageId = messageId,
                    chatId = chatId,
                    recipientNodeId = recipientId,
                    qualifiedDirectReferrals = ReferralRankStore.qualifiedDirectCount(appContext),
                )
                chatRepository.insertLocalFileMessage(
                    chatId = chatId,
                    recipientId = recipientId,
                    messageId = messageId,
                    content = FileTransferRouter.formatPlaceholder(
                        prepared.displayName,
                        prepared.mediaType,
                        prepared.totalBytes,
                    ),
                    timestamp = System.currentTimeMillis(),
                )
                fileTransferRouter.pumpOutgoing()
            }
            uiState.update { it.copy(scrollToBottom = true) }
        } catch (e: Exception) {
            Log.w("ChatFileBatchSender", "File prepare failed", e)
            val message = e.message.orEmpty()
            if (message.contains("binding is not pinned")) {
                // First contact between these phones for files: push our signed HELLO so the
                // recipient can pin us and reply; durable transport delivers it when online.
                targetRecipientId?.let { fileTransferRouter.requestExchangeBinding(it) }
                uiState.update {
                    it.copy(error = appContext.getString(R.string.cd_key_pending))
                }
            } else {
                uiState.update { it.copy(error = appContext.getString(R.string.cd_file_not_sent, e.message)) }
            }
        } finally {
            uiState.update { it.copy(isPreparingFile = false) }
        }
    }
}
