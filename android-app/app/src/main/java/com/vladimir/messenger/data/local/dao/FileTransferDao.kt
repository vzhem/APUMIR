package com.vladimir.messenger.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.vladimir.messenger.data.local.entity.FileTransferChunkEntity
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import kotlinx.coroutines.flow.Flow

/** Сколько передач в одном состоянии: строка отчёта «Логи» без чтения всех строк. */
data class TransferStateCount(
    val state: String,
    val total: Long,
)

/** Код ошибки передачи и число таких записей: объясняют «ошибок N» без имён файлов. */
data class TransferErrorCount(
    val errorCode: String?,
    val total: Int,
)

@Dao
interface FileTransferDao {
    @Query("SELECT * FROM file_transfers WHERE displayName LIKE 'apu-story-video-%'")
    suspend fun getStoryVideoTransfers(): List<FileTransferEntity>

    /**
     * Передачи, которые видны в чате как карточки файлов.
     *
     * Служебные ролики остаются в file_transfers для транспортной докачки и
     * кольца принятых байтов вокруг аватара, но не становятся вложениями чата.
     */
    @Query(
        "SELECT * FROM file_transfers WHERE chatId = :chatId " +
            "AND displayName NOT LIKE 'apu-story-video-%' " +
            "AND displayName NOT LIKE 'apu-avatar-video-%' " +
            "ORDER BY createdAtMs ASC"
    )
    fun observeForChat(chatId: String): Flow<List<FileTransferEntity>>

    /** Ограниченная выборка служебного чата для отчёта о месте и уборки копий обновления. */
    @Query("SELECT * FROM file_transfers WHERE chatId = :chatId ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun getForChatLimited(chatId: String, limit: Int): List<FileTransferEntity>

    /**
     * Состояния очереди передач одним запросом (COMPLETE/FAILED/WAITING_RECIPIENT/…).
     * Нужен отчёту «Логи» и сводке в настройках: у владельца не должно быть
     * «голословного» скриншота без цифр о том, что сейчас с файлами.
     */
    @Query("SELECT state, COUNT(*) AS total FROM file_transfers GROUP BY state")
    suspend fun transferStateCounts(): List<TransferStateCount>

    /**
     * Почему передачи падали: коды ошибок без имён файлов и путей.
     * Сводка «ошибок 14» без этого выглядит голословно.
     */
    @Query(
        """
        SELECT errorCode AS errorCode, COUNT(*) AS total
        FROM file_transfers
        WHERE state = 'FAILED' AND errorCode IS NOT NULL
        GROUP BY errorCode
        ORDER BY total DESC
        LIMIT 5
        """
    )
    suspend fun transferErrorCounts(): List<TransferErrorCount>

    /** Когда последний раз падала передача (для «последняя ошибка N назад»). */
    @Query("SELECT MAX(updatedAtMs) FROM file_transfers WHERE state = 'FAILED'")
    suspend fun lastFailureAtMs(): Long?

    @Query("SELECT * FROM file_transfers WHERE transferId = :transferId")
    suspend fun getTransfer(transferId: String): FileTransferEntity?

    /** Message IDs are global: a transfer in any chat makes this ID ambiguous. */
    @Query("SELECT EXISTS(SELECT 1 FROM file_transfers WHERE messageId = :messageId)")
    suspend fun hasMessageTransfer(messageId: String): Boolean

    @Query("SELECT * FROM file_transfers WHERE transferId IN (:transferIds)")
    suspend fun getTransfersByIds(transferIds: List<String>): List<FileTransferEntity>

    @Query(
        "SELECT * FROM file_transfers WHERE messageId = :messageId AND direction = 'OUTGOING' " +
            "ORDER BY createdAtMs DESC"
    )
    suspend fun getOutgoingForMessage(messageId: String): List<FileTransferEntity>

    @Query(
        """
        SELECT * FROM file_transfers
        WHERE direction = 'OUTGOING'
          AND state IN ('PREPARED', 'TRANSFERRING', 'SENT')
          AND expiresAtMs > :nowMs
        ORDER BY createdAtMs ASC
        """
    )
    suspend fun getActiveOutgoing(nowMs: Long): List<FileTransferEntity>

    /**
     * Недособранные входящие: получатель периодически повторяет ACK,
     * иначе отправитель после обрыва прямого канала не сдвигает окно.
     */
    @Query(
        """
        SELECT * FROM file_transfers
        WHERE direction = 'INCOMING'
          AND state IN ('OFFERED', 'TRANSFERRING')
          AND expiresAtMs > :nowMs
        ORDER BY updatedAtMs ASC
        LIMIT 16
        """
    )
    suspend fun getActiveIncoming(nowMs: Long): List<FileTransferEntity>

    /**
     * Только видеоаватары: уведомляет UI при изменении байтов, без частого
     * опроса базы. VERIFYING/COMPLETE нужны на время проверки и восстановления
     * после остановки процесса; активные передачи не вытесняются завершёнными.
     */
    @Query(
        """
        SELECT * FROM file_transfers
        WHERE direction = 'INCOMING' AND displayName LIKE 'apu-avatar-video-%'
          AND state IN ('OFFERED', 'TRANSFERRING', 'VERIFYING', 'COMPLETE')
        ORDER BY CASE WHEN state = 'COMPLETE' THEN 1 ELSE 0 END, updatedAtMs DESC
        LIMIT 512
        """
    )
    fun observeAvatarVideoIncoming(): Flow<List<FileTransferEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransferIgnore(transfer: FileTransferEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChunk(chunk: FileTransferChunkEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertChunkIgnore(chunk: FileTransferChunkEntity): Long

    @Query("SELECT COUNT(*) FROM file_transfer_chunks WHERE transferId = :transferId")
    suspend fun countChunks(transferId: String): Long

    /** Убрать строку одного куска (приёмник выбросил кусок, не прошедший проверку подлинности). */
    @Query("DELETE FROM file_transfer_chunks WHERE transferId = :transferId AND chunkIndex = :chunkIndex")
    suspend fun deleteChunk(transferId: String, chunkIndex: Long): Int

    /**
     * Откат прогресса приёма после выбрасывания непроверенных кусков: в отличие
     * от [advanceProgress], счётчики здесь законно УМЕНЬШАЮТСЯ (кусков на диске
     * стало меньше), поэтому монотонный страж для этого вызова не применим.
     */
    @Query(
        """
        UPDATE file_transfers
        SET state = :state,
            completedChunks = :completedChunks,
            transferredBytes = :transferredBytes,
            updatedAtMs = :updatedAtMs,
            errorCode = :errorCode
        WHERE transferId = :transferId
          AND state NOT IN ('COMPLETE', 'CANCELLED')
        """
    )
    suspend fun resetProgress(
        transferId: String,
        state: String,
        completedChunks: Long,
        transferredBytes: Long,
        updatedAtMs: Long,
        errorCode: String?,
    ): Int

    @Query(
        """
        SELECT COALESCE(SUM(ciphertextBytes - 16), 0)
        FROM file_transfer_chunks
        WHERE transferId = :transferId
        """
    )
    suspend fun receivedPlaintextBytes(transferId: String): Long

    @Query(
        """
        UPDATE file_transfers
        SET state = :state,
            completedChunks = :completedChunks,
            transferredBytes = :transferredBytes,
            updatedAtMs = :updatedAtMs,
            errorCode = :errorCode
        WHERE transferId = :transferId
          AND :completedChunks >= completedChunks
          AND :completedChunks <= chunkCount
          AND :transferredBytes >= transferredBytes
          AND :transferredBytes <= totalBytes
          AND state NOT IN ('COMPLETE', 'CANCELLED')
        """
    )
    suspend fun advanceProgress(
        transferId: String,
        state: String,
        completedChunks: Long,
        transferredBytes: Long,
        updatedAtMs: Long,
        errorCode: String?,
    ): Int

    @Query(
        """
        SELECT * FROM file_transfer_chunks
        WHERE transferId = :transferId
        ORDER BY chunkIndex ASC
        """
    )
    suspend fun getChunks(transferId: String): List<FileTransferChunkEntity>

    /**
     * Просроченные незавершённые передачи — «потеряшки»: срок прошёл, а строка и
     * зашифрованные куски остались. Уборка (`FileTransferRouter.purgeExpiredTransfers`)
     * сначала берёт их списком, чтобы удалить и куски, а не только строку.
     * Владелец 2026-10-07: «некоторые потеряшки живут в очереди вечно?» — жили.
     */
    @Query(
        """
        SELECT * FROM file_transfers
        WHERE expiresAtMs < :nowMs AND state != 'COMPLETE'
        ORDER BY expiresAtMs ASC
        LIMIT :limit
        """
    )
    suspend fun getExpiredIncomplete(nowMs: Long, limit: Int): List<FileTransferEntity>

    /**
     * То же, но без SEEDING: строки авторской раздачи роя в вечном режиме
     * ([FileRetentionSettings]) не потеряшки — телефон отдаёт файл новичкам,
     * пока живёт копия, и уборка их не трогает.
     */
    @Query(
        """
        SELECT * FROM file_transfers
        WHERE expiresAtMs < :nowMs AND state != 'COMPLETE' AND state != 'SEEDING'
        ORDER BY expiresAtMs ASC
        LIMIT :limit
        """
    )
    suspend fun getExpiredIncompleteExcludingSeeding(nowMs: Long, limit: Int): List<FileTransferEntity>

    @Query("SELECT DISTINCT messageId FROM file_transfers WHERE chatId = :chatId AND displayName NOT LIKE 'apu-story-video-%' AND displayName NOT LIKE 'apu-avatar-video-%' LIMIT :limit")
    suspend fun chatTransferMessageIdsForClear(chatId: String, limit: Int): List<String>

    /** The recipient's file placeholder is derived from the transfer ID, not the sender's message ID. */
    @Query("SELECT DISTINCT 'file-' || transferId FROM file_transfers WHERE chatId = :chatId AND displayName NOT LIKE 'apu-story-video-%' AND displayName NOT LIKE 'apu-avatar-video-%' LIMIT :limit")
    suspend fun chatTransferAliasesForClear(chatId: String, limit: Int): List<String>

    @Query("SELECT * FROM file_transfers WHERE chatId = :chatId AND (messageId IN (:ids) OR ('file-' || transferId) IN (:ids)) AND displayName NOT LIKE 'apu-story-video-%' AND displayName NOT LIKE 'apu-avatar-video-%' LIMIT :limit")
    suspend fun chatTransfersForClear(chatId: String, ids: List<String>, limit: Int): List<FileTransferEntity>

    @Query("SELECT * FROM file_transfers WHERE chatId = :chatId AND messageId IN (:ids) AND displayName NOT LIKE 'apu-story-video-%' AND displayName NOT LIKE 'apu-avatar-video-%' LIMIT :limit")
    suspend fun chatTransfersForMessageIds(chatId: String, ids: List<String>, limit: Int): List<FileTransferEntity>

    @Query("DELETE FROM file_transfers WHERE chatId = :chatId AND messageId IN (:ids) AND displayName NOT LIKE 'apu-story-video-%' AND displayName NOT LIKE 'apu-avatar-video-%'")
    suspend fun deleteChatMessageTransfers(chatId: String, ids: List<String>): Int

    @Query("DELETE FROM file_transfers WHERE transferId = :transferId")
    suspend fun deleteTransfer(transferId: String): Int

    /** Пользовательская «очистка зависших»: отменяет все незавершённые ИСХОДЯЩИЕ передачи. */
    @Query(
        """
        UPDATE file_transfers
        SET state = 'CANCELLED', updatedAtMs = :nowMs
        WHERE direction = 'OUTGOING'
          AND state IN ('PREPARED', 'TRANSFERRING', 'SENT')
        """
    )
    suspend fun cancelAllOutgoing(nowMs: Long): Int

    @Query("SELECT * FROM file_transfers WHERE direction = 'OUTGOING' AND state = 'WAITING_RECIPIENT'")
    suspend fun getWaitingRecipient(): List<FileTransferEntity>

    /** Уже у хранителя (одного или нескольких), получатель ещё не подтвердил: можно добавить копию (этап 8). */
    @Query("SELECT * FROM file_transfers WHERE direction = 'OUTGOING' AND state = 'CUSTODIED' AND expiresAtMs > :nowMs")
    suspend fun getCustodied(nowMs: Long): List<FileTransferEntity>

    @Query(
        """
        UPDATE file_transfers
        SET state = 'TRANSFERRING', updatedAtMs = :nowMs
        WHERE direction = 'OUTGOING' AND state = 'WAITING_RECIPIENT'
        """
    )
    suspend fun resumeAllWaitingRecipient(nowMs: Long): Int

    @Query("SELECT * FROM file_transfers WHERE state = 'CANCELLED'")
    suspend fun getCancelled(): List<FileTransferEntity>

    // ── Хранение у третьего телефона (этап 7 роя) ──────────────────────────
    // Чужой файл на хранении - строка direction = 'CUSTODY': peerNodeId =
    // получатель, originNodeId = отправитель (схема 19 → 20).
    // Состояния: HOLDING (собираем куски от отправителя) → FORWARDING (получатель
    // в сети, отдаём) → COMPLETE (получатель подтвердил всё, куски удалены).

    @Query(
        """
        SELECT * FROM file_transfers
        WHERE direction = 'CUSTODY' AND state IN ('HOLDING', 'FORWARDING')
          AND expiresAtMs > :nowMs
        ORDER BY createdAtMs ASC
        """
    )
    suspend fun getActiveCustody(nowMs: Long): List<FileTransferEntity>

    @Query(
        """
        SELECT * FROM file_transfers
        WHERE direction = 'CUSTODY' AND peerNodeId = :recipientId
          AND state IN ('HOLDING', 'FORWARDING') AND expiresAtMs > :nowMs
        ORDER BY createdAtMs ASC
        """
    )
    suspend fun getCustodyForRecipient(recipientId: String, nowMs: Long): List<FileTransferEntity>

    @Query("SELECT * FROM file_transfers WHERE direction = 'CUSTODY' AND (expiresAtMs <= :nowMs OR state = 'COMPLETE')")
    suspend fun getFinishedCustody(nowMs: Long): List<FileTransferEntity>

    @Query("SELECT COUNT(*) FROM file_transfers WHERE direction = 'CUSTODY' AND state IN ('HOLDING', 'FORWARDING')")
    suspend fun countActiveCustody(): Int

    /** Сколько чужих исходящих (одного отправителя) уже держим: защита от затопления одним узлом. */
    @Query(
        """
        SELECT COUNT(*) FROM file_transfers
        WHERE direction = 'CUSTODY' AND originNodeId = :originId AND state IN ('HOLDING', 'FORWARDING')
        """
    )
    suspend fun countActiveCustodyFrom(originId: String): Int

    /**
     * Файл давно у хранителя, а получатель так и не подтвердил: вернуть в
     * обычную очередь, чтобы отправитель попробовал и напрямую (см.
     * FileCustodySender.DIRECT_RETRY_AFTER_MS).
     */
    @Query(
        """
        UPDATE file_transfers
        SET state = 'TRANSFERRING', updatedAtMs = :nowMs
        WHERE direction = 'OUTGOING' AND state = 'CUSTODIED' AND updatedAtMs < :olderThanMs
        """
    )
    suspend fun resumeStaleCustodied(nowMs: Long, olderThanMs: Long): Int

    /** Сколько чужих байт (шифротекста) держим для других: строка в настройках. */
    @Query(
        """
        SELECT COALESCE(SUM(ciphertextBytes), 0) FROM file_transfer_chunks
        WHERE transferId IN (SELECT transferId FROM file_transfers WHERE direction = 'CUSTODY')
        """
    )
    suspend fun custodyHeldBytes(): Long

    /** Кому отдали на хранение (исходящая) / от кого пересланное (входящая); пусто - напрямую. */
    @Query("UPDATE file_transfers SET custodianNodeId = :custodianNodeId, updatedAtMs = :updatedAtMs WHERE transferId = :transferId")
    suspend fun setCustodian(transferId: String, custodianNodeId: String, updatedAtMs: Long): Int

    @Query("SELECT * FROM file_transfers WHERE state = 'COMPLETE'")
    suspend fun getCompleted(): List<FileTransferEntity>

    /**
     * Строки медиатеки телефона: завершённые и раздающие роя, кроме чужой
     * кастодии (CUSTODY — не данные владельца, у них свой срок).
     */
    @Query(
        """
        SELECT * FROM file_transfers
        WHERE state IN ('COMPLETE', 'SEEDING') AND direction != 'CUSTODY'
        ORDER BY createdAtMs DESC
        """
    )
    suspend fun getLibraryRows(): List<FileTransferEntity>

    /**
     * Передачи, положенные владельцем в «Избранное»: файлы этих передач уборка
     * по сроку не трогает, пока жива запись в `saved_items` (задача 36).
     */
    @Query("SELECT transferId FROM saved_items WHERE transferId IS NOT NULL")
    suspend fun getSavedLinkedTransferIds(): List<String>

    /**
     * Передачи одного файла в одном чате (рой, этап 9: файл группы). У
     * автора это исходящие каждому просителю, у участника - его входящая;
     * по ним карточка файла в ленте показывает ход раздачи и приёма.
     */
    @Query("SELECT * FROM file_transfers WHERE chatId = :chatId AND fileSha256 = :fileSha256 ORDER BY createdAtMs ASC")
    suspend fun getForFile(chatId: String, fileSha256: String): List<FileTransferEntity>

    /**
     * Раунд 120: уже принятый (COMPLETE) тот же файл от того же собеседника
     * в том же чате, с неистёкшим сроком. По нему повторное предложение
     * того же файла завершается локальной копией - без качания байтов.
     */
    @Query(
        "SELECT * FROM file_transfers " +
            "WHERE direction = 'INCOMING' AND state = 'COMPLETE' " +
            "AND chatId = :chatId AND peerNodeId = :peerNodeId " +
            "AND fileSha256 = :fileSha256 AND expiresAtMs > :nowMs " +
            "ORDER BY createdAtMs DESC LIMIT 1"
    )
    suspend fun getCompletedIncomingSameFile(
        chatId: String,
        peerNodeId: String,
        fileSha256: String,
        nowMs: Long,
    ): FileTransferEntity?

    /**
     * Раунд 122: тот же файл УЖЕ ЕДЕТ от любого отправителя (просили у
     * нескольких хранителей роя). Новое предложение того же файла
     * отклоняется, пока первый источник активен (живость - по updatedAtMs).
     */
    @Query(
        "SELECT * FROM file_transfers " +
            "WHERE direction = 'INCOMING' AND state NOT IN ('COMPLETE', 'FAILED', 'CANCELLED') " +
            "AND chatId = :chatId AND fileSha256 = :fileSha256 AND expiresAtMs > :nowMs " +
            "ORDER BY createdAtMs DESC LIMIT 1"
    )
    suspend fun getActiveIncomingSameFile(
        chatId: String,
        fileSha256: String,
        nowMs: Long,
    ): FileTransferEntity?

    /**
     * Раунд 123: другие АКТИВНЫЕ источники того же файла (кроме указанной
     * передачи). Зеркалирование кусков и уборка после победителя.
     */
    @Query(
        "SELECT * FROM file_transfers " +
            "WHERE direction = 'INCOMING' AND state NOT IN ('COMPLETE', 'FAILED', 'CANCELLED') " +
            "AND chatId = :chatId AND fileSha256 = :fileSha256 AND transferId != :transferId " +
            "AND expiresAtMs > :nowMs " +
            "ORDER BY createdAtMs ASC"
    )
    suspend fun getActiveIncomingSameFileExcept(
        chatId: String,
        transferId: String,
        fileSha256: String,
        nowMs: Long,
    ): List<FileTransferEntity>

    /**
     * Мои групповые копии (K2, v11.70.25): строка `OUTGOING`/`SEEDING` -
     * файл группы, зашифрованный один раз общим ключом; куски из неё уходят
     * любому участнику по его просьбе (GroupFileSeeder). Обычный передатчик
     * такие строки не трогает (состояние не из его списка).
     */
    @Query("SELECT * FROM file_transfers WHERE direction = 'OUTGOING' AND state = 'SEEDING'")
    suspend fun getSeeding(): List<FileTransferEntity>

    /** Live inventory for the seeding dashboard; it never scans completed history. */
    @Query(
        "SELECT * FROM file_transfers WHERE direction = 'OUTGOING' AND state = 'SEEDING' " +
            "ORDER BY createdAtMs DESC LIMIT :limit"
    )
    fun observeSeedingTransfers(limit: Int): Flow<List<FileTransferEntity>>

    @Transaction
    suspend fun insertNewTransfer(transfer: FileTransferEntity): Boolean =
        insertTransferIgnore(transfer) != -1L
}
