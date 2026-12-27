package com.vladimir.messenger.data.file

import com.vladimir.messenger.data.local.dao.FileTransferDao
import com.vladimir.messenger.data.local.dao.TransferErrorCount
import com.vladimir.messenger.data.local.dao.TransferStateCount
import com.vladimir.messenger.data.local.entity.FileTransferChunkEntity
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory fake mirroring the Room guards (IGNORE inserts, monotonic progress) for JVM tests. */
class FakeFileTransferDao : FileTransferDao {
    private val transfers = LinkedHashMap<String, FileTransferEntity>()
    private val chunks = HashMap<Pair<String, Long>, FileTransferChunkEntity>()
    private val observe = MutableStateFlow(0)

    override suspend fun getStoryVideoTransfers(): List<FileTransferEntity> =
        transfers.values.filter { it.displayName.startsWith("apu-story-video-") }

    override fun observeForChat(chatId: String): Flow<List<FileTransferEntity>> =
        observe.map { transfers.values.filter { entity -> entity.chatId == chatId } }

    override fun observeSeedingTransfers(limit: Int): Flow<List<FileTransferEntity>> =
        observe.map {
            transfers.values
                .filter { entity -> entity.direction == "OUTGOING" && entity.state == "SEEDING" }
                .sortedByDescending { entity -> entity.createdAtMs }
                .take(limit.coerceAtLeast(0))
        }

    override suspend fun getForChatLimited(chatId: String, limit: Int): List<FileTransferEntity> =
        transfers.values.filter { it.chatId == chatId }
            .sortedByDescending { it.updatedAtMs }
            .take(limit.coerceAtLeast(0))

    override suspend fun getTransfer(transferId: String): FileTransferEntity? = transfers[transferId]

    override suspend fun hasMessageTransfer(messageId: String): Boolean =
        transfers.values.any { it.messageId == messageId }

    override suspend fun getTransfersByIds(transferIds: List<String>): List<FileTransferEntity> =
        transferIds.mapNotNull(transfers::get)

    override suspend fun getOutgoingForMessage(messageId: String): List<FileTransferEntity> =
        transfers.values
            .filter { it.messageId == messageId && it.direction == "OUTGOING" }
            .sortedByDescending { it.createdAtMs }

    // Сводка для отчёта «Логи»: те же три запроса, что и в Room, но по памяти.
    override suspend fun transferStateCounts(): List<TransferStateCount> =
        transfers.values
            .groupBy { it.state }
            .map { (state, rows) -> TransferStateCount(state, rows.size.toLong()) }
            .sortedBy { it.state }

    override suspend fun transferErrorCounts(): List<TransferErrorCount> =
        transfers.values
            .filter { it.state == "FAILED" && it.errorCode != null }
            .groupBy { it.errorCode }
            .map { (code, rows) -> TransferErrorCount(code, rows.size) }
            .sortedBy { it.errorCode.orEmpty() }

    override suspend fun lastFailureAtMs(): Long? =
        transfers.values.filter { it.state == "FAILED" }.maxOfOrNull { it.updatedAtMs }

    override suspend fun getActiveOutgoing(nowMs: Long): List<FileTransferEntity> =
        transfers.values
            .filter {
                it.direction == "OUTGOING" &&
                    it.state in setOf("PREPARED", "TRANSFERRING", "SENT") &&
                    it.expiresAtMs > nowMs
            }
            .sortedBy { it.createdAtMs }

    override suspend fun getActiveIncoming(nowMs: Long): List<FileTransferEntity> =
        transfers.values
            .filter {
                it.direction == "INCOMING" &&
                    it.state in setOf("OFFERED", "TRANSFERRING") &&
                    it.expiresAtMs > nowMs
            }
            .sortedBy { it.updatedAtMs }
            .take(16)

    override fun observeAvatarVideoIncoming(): Flow<List<FileTransferEntity>> =
        observe.map {
            transfers.values
                .filter { entity ->
                    entity.direction == "INCOMING" &&
                        entity.displayName.startsWith("apu-avatar-video-", ignoreCase = true) &&
                        entity.state in setOf("OFFERED", "TRANSFERRING", "VERIFYING", "COMPLETE")
                }
                .sortedWith(compareBy<FileTransferEntity> { entity -> entity.state == "COMPLETE" }
                    .thenByDescending { entity -> entity.updatedAtMs })
                .take(512)
        }

    override suspend fun insertTransferIgnore(transfer: FileTransferEntity): Long {
        if (transfers.containsKey(transfer.transferId)) return -1L
        transfers[transfer.transferId] = transfer
        observe.value += 1
        return 1L
    }

    override suspend fun upsertChunk(chunk: FileTransferChunkEntity) {
        chunks[chunk.transferId to chunk.chunkIndex] = chunk
    }

    override suspend fun insertChunkIgnore(chunk: FileTransferChunkEntity): Long {
        val key = chunk.transferId to chunk.chunkIndex
        if (chunks.containsKey(key)) return -1L
        chunks[key] = chunk
        return 1L
    }

    override suspend fun countChunks(transferId: String): Long =
        chunks.keys.count { it.first == transferId }.toLong()

    override suspend fun deleteChunk(transferId: String, chunkIndex: Long): Int =
        if (chunks.remove(transferId to chunkIndex) != null) 1 else 0

    // Откат прогресса при ремонте приёма: счётчики здесь законно уменьшаются,
    // монотонный страж advanceProgress для этого вызова не применим.
    override suspend fun resetProgress(
        transferId: String,
        state: String,
        completedChunks: Long,
        transferredBytes: Long,
        updatedAtMs: Long,
        errorCode: String?,
    ): Int {
        val current = transfers[transferId] ?: return 0
        if (current.state == "COMPLETE" || current.state == "CANCELLED") return 0
        transfers[transferId] = current.copy(
            state = state,
            completedChunks = completedChunks,
            transferredBytes = transferredBytes,
            updatedAtMs = updatedAtMs,
            errorCode = errorCode,
        )
        observe.value += 1
        return 1
    }

    override suspend fun receivedPlaintextBytes(transferId: String): Long =
        chunks.filterKeys { it.first == transferId }.values.sumOf {
            it.ciphertextBytes - FileTransferChunkStore.AEAD_TAG_BYTES
        }

    override suspend fun advanceProgress(
        transferId: String,
        state: String,
        completedChunks: Long,
        transferredBytes: Long,
        updatedAtMs: Long,
        errorCode: String?,
    ): Int {
        val current = transfers[transferId] ?: return 0
        if (completedChunks < current.completedChunks ||
            completedChunks > current.chunkCount ||
            transferredBytes < current.transferredBytes ||
            transferredBytes > current.totalBytes
        ) {
            return 0
        }
        transfers[transferId] = current.copy(
            state = state,
            completedChunks = completedChunks,
            transferredBytes = transferredBytes,
            updatedAtMs = updatedAtMs,
            errorCode = errorCode,
        )
        observe.value += 1
        return 1
    }

    override suspend fun getChunks(transferId: String): List<FileTransferChunkEntity> =
        chunks.filterKeys { it.first == transferId }.values.sortedBy { it.chunkIndex }

    /** Просроченные незавершённые — «потеряшки»: их убирает FileTransferRouter. */
    override suspend fun getExpiredIncomplete(nowMs: Long, limit: Int): List<FileTransferEntity> =
        transfers.values
            .filter { it.expiresAtMs < nowMs && it.state != "COMPLETE" }
            .sortedBy { it.expiresAtMs }
            .take(limit)

    /** Вечный режим: просроченная раздача роя — не потеряшка. */
    override suspend fun getExpiredIncompleteExcludingSeeding(
        nowMs: Long,
        limit: Int,
    ): List<FileTransferEntity> =
        transfers.values
            .filter { it.expiresAtMs < nowMs && it.state != "COMPLETE" && it.state != "SEEDING" }
            .sortedBy { it.expiresAtMs }
            .take(limit)

    override suspend fun chatTransferMessageIdsForClear(chatId: String, limit: Int): List<String> =
        transfers.values.filter { it.chatId == chatId && !it.displayName.startsWith("apu-story-video-", true) && !it.displayName.startsWith("apu-avatar-video-", true) }
            .map { it.messageId }.distinct().take(limit)

    override suspend fun chatTransferAliasesForClear(chatId: String, limit: Int): List<String> =
        transfers.values.filter { it.chatId == chatId && !it.displayName.startsWith("apu-story-video-", true) && !it.displayName.startsWith("apu-avatar-video-", true) }
            .map { "file-${it.transferId}" }.distinct().take(limit)

    override suspend fun chatTransfersForClear(chatId: String, ids: List<String>, limit: Int): List<FileTransferEntity> =
        transfers.values.filter { it.chatId == chatId && (it.messageId in ids || "file-${it.transferId}" in ids) &&
            !it.displayName.startsWith("apu-story-video-", true) && !it.displayName.startsWith("apu-avatar-video-", true) }.take(limit)

    override suspend fun chatTransfersForMessageIds(chatId: String, ids: List<String>, limit: Int): List<FileTransferEntity> =
        transfers.values.filter { it.chatId == chatId && it.messageId in ids &&
            !it.displayName.startsWith("apu-story-video-", true) && !it.displayName.startsWith("apu-avatar-video-", true) }.take(limit)

    override suspend fun deleteChatMessageTransfers(chatId: String, ids: List<String>): Int {
        val matching = transfers.values.filter {
            it.chatId == chatId && it.messageId in ids &&
                !it.displayName.startsWith("apu-story-video-", ignoreCase = true) &&
                !it.displayName.startsWith("apu-avatar-video-", ignoreCase = true)
        }.map { it.transferId }
        matching.forEach { deleteTransfer(it) }
        return matching.size
    }

    override suspend fun deleteTransfer(transferId: String): Int {
        chunks.keys.filter { it.first == transferId }.forEach(chunks::remove)
        return if (transfers.remove(transferId) != null) 1 else 0
    }

    override suspend fun cancelAllOutgoing(nowMs: Long): Int {
        var n = 0
        transfers.replaceAll { _, e ->
            if (e.direction == "OUTGOING" && e.state in setOf("PREPARED", "TRANSFERRING", "SENT")) {
                n++; e.copy(state = "CANCELLED", updatedAtMs = nowMs)
            } else e
        }
        observe.value += 1
        return n
    }

    override suspend fun getWaitingRecipient(): List<FileTransferEntity> =
        transfers.values.filter { it.direction == "OUTGOING" && it.state == "WAITING_RECIPIENT" }

    override suspend fun getCustodied(nowMs: Long): List<FileTransferEntity> =
        transfers.values.filter { it.direction == "OUTGOING" && it.state == "CUSTODIED" && it.expiresAtMs > nowMs }

    override suspend fun resumeAllWaitingRecipient(nowMs: Long): Int {
        var n = 0
        transfers.replaceAll { _, e ->
            if (e.direction == "OUTGOING" && e.state == "WAITING_RECIPIENT") {
                n++; e.copy(state = "TRANSFERRING", updatedAtMs = nowMs)
            } else e
        }
        return n
    }

    override suspend fun getCancelled(): List<FileTransferEntity> =
        transfers.values.filter { it.state == "CANCELLED" }

    private val custodyStates = setOf("HOLDING", "FORWARDING")

    override suspend fun getActiveCustody(nowMs: Long): List<FileTransferEntity> =
        transfers.values
            .filter { it.direction == "CUSTODY" && it.state in custodyStates && it.expiresAtMs > nowMs }
            .sortedBy { it.createdAtMs }

    override suspend fun getCustodyForRecipient(recipientId: String, nowMs: Long): List<FileTransferEntity> =
        getActiveCustody(nowMs).filter { it.peerNodeId == recipientId }

    override suspend fun getFinishedCustody(nowMs: Long): List<FileTransferEntity> =
        transfers.values.filter { it.direction == "CUSTODY" && (it.expiresAtMs <= nowMs || it.state == "COMPLETE") }

    override suspend fun countActiveCustody(): Int =
        transfers.values.count { it.direction == "CUSTODY" && it.state in custodyStates }

    override suspend fun countActiveCustodyFrom(originId: String): Int =
        transfers.values.count { it.direction == "CUSTODY" && it.state in custodyStates && it.originNodeId == originId }

    override suspend fun resumeStaleCustodied(nowMs: Long, olderThanMs: Long): Int {
        var n = 0
        transfers.replaceAll { _, e ->
            if (e.direction == "OUTGOING" && e.state == "CUSTODIED" && e.updatedAtMs < olderThanMs) {
                n++; e.copy(state = "TRANSFERRING", updatedAtMs = nowMs)
            } else e
        }
        return n
    }

    override suspend fun custodyHeldBytes(): Long {
        val custody = transfers.values.filter { it.direction == "CUSTODY" }.map { it.transferId }.toSet()
        return chunks.filterKeys { it.first in custody }.values.sumOf { it.ciphertextBytes }
    }

    override suspend fun setCustodian(transferId: String, custodianNodeId: String, updatedAtMs: Long): Int {
        val current = transfers[transferId] ?: return 0
        transfers[transferId] = current.copy(custodianNodeId = custodianNodeId, updatedAtMs = updatedAtMs)
        observe.value += 1
        return 1
    }

    override suspend fun getCompleted(): List<FileTransferEntity> =
        transfers.values.filter { it.state == "COMPLETE" }

    override suspend fun getSavedLinkedTransferIds(): List<String> = emptyList()

    override suspend fun getLibraryRows(): List<FileTransferEntity> =
        transfers.values
            .filter { (it.state == "COMPLETE" || it.state == "SEEDING") && it.direction != "CUSTODY" }
            .sortedByDescending { it.createdAtMs }

    override suspend fun getForFile(chatId: String, fileSha256: String): List<FileTransferEntity> =
        transfers.values.filter { it.chatId == chatId && it.fileSha256 == fileSha256 }.sortedBy { it.createdAtMs }

    override suspend fun getCompletedIncomingSameFile(
        chatId: String,
        peerNodeId: String,
        fileSha256: String,
        nowMs: Long,
    ): FileTransferEntity? =
        transfers.values
            .filter {
                it.direction == "INCOMING" &&
                    it.state == "COMPLETE" &&
                    it.chatId == chatId &&
                    it.peerNodeId == peerNodeId &&
                    it.fileSha256 == fileSha256 &&
                    it.expiresAtMs > nowMs
            }
            .maxByOrNull { it.createdAtMs }

    override suspend fun getActiveIncomingSameFile(
        chatId: String,
        fileSha256: String,
        nowMs: Long,
    ): FileTransferEntity? =
        transfers.values
            .filter {
                it.direction == "INCOMING" &&
                    it.state != "COMPLETE" &&
                    it.state != "FAILED" &&
                    it.state != "CANCELLED" &&
                    it.chatId == chatId &&
                    it.fileSha256 == fileSha256 &&
                    it.expiresAtMs > nowMs
            }
            .maxByOrNull { it.createdAtMs }

    override suspend fun getActiveIncomingSameFileExcept(
        chatId: String,
        transferId: String,
        fileSha256: String,
        nowMs: Long,
    ): List<FileTransferEntity> =
        transfers.values
            .filter {
                it.direction == "INCOMING" &&
                    it.state != "COMPLETE" &&
                    it.state != "FAILED" &&
                    it.state != "CANCELLED" &&
                    it.chatId == chatId &&
                    it.transferId != transferId &&
                    it.fileSha256 == fileSha256 &&
                    it.expiresAtMs > nowMs
            }
            .sortedBy { it.createdAtMs }

    override suspend fun getSeeding(): List<FileTransferEntity> =
        transfers.values.filter { it.direction == "OUTGOING" && it.state == "SEEDING" }

    override suspend fun insertNewTransfer(transfer: FileTransferEntity): Boolean =
        insertTransferIgnore(transfer) != -1L
}
