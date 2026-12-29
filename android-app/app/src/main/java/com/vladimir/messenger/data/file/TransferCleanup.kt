package com.vladimir.messenger.data.file

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Пользовательская уборка передач: вынесено из [FileTransferRouter] (потолок
 * строк god-файла). Поведение один в один; расширения того же пакета зовутся
 * как прежние методы роутера.
 */
private const val TAG = "FileTransferRouter"

/**
 * Пользовательская «очистка зависших» (настройки → Передача файлов): отменяет все
 * незавершённые ИСХОДЯЩИЕ передачи (передатчик больше не пытается их докачать) и
 * удаляет их локальные зашифрованные куски. Входящие и завершённые не трогает.
 * @return число отменённых передач.
 */
suspend fun FileTransferRouter.cancelStalledOutgoing(): Int = withContext(Dispatchers.IO) {
    outgoingTransferMutex.lock()
    try {
        val cancelled = transferDao.cancelAllOutgoing(System.currentTimeMillis())
        val rows = transferDao.getCancelled()
        var cleanedFiles = 0
        for (row in rows) {
            runCatching { FileTransferKeyVault.deleteKey(appContext, row.transferId) }
            if (row.direction == "OUTGOING") deleteOutgoingPreview(row.transferId)
            if (runCatching { chunkStore.deleteTransfer(row.transferId) }.getOrDefault(false)) {
                cleanedFiles++
            }
        }
        Log.i(TAG, "Cancelled $cancelled stalled outgoing transfers (files cleaned: $cleanedFiles)")
        cancelled
    } finally {
        outgoingTransferMutex.unlock()
    }
}

/**
 * Освобождает место: удаляет локальные файлы (куски и принятые копии) завершённых
 * передач и их строки истории. Принятые файлы, уже сохранённые пользователем в папку,
 * остаются у него.
 * @return число очищенных передач.
 */
suspend fun FileTransferRouter.purgeCompletedTransfers(): Int {
    // «Избранное» владельца не трогаем и ручной очисткой: запись жива — жив и файл.
    val savedIds = runCatching { transferDao.getSavedLinkedTransferIds().toHashSet() }
        .getOrDefault(emptySet())
    val completed = transferDao.getCompleted().filter { it.transferId !in savedIds }
    for (row in completed) {
        runCatching { chunkStore.deleteTransfer(row.transferId) }
        runCatching { receivedStore.deleteTransfer(row.transferId) }
        deleteAssembledSent(row.transferId)
        transferDao.deleteTransfer(row.transferId)
    }
    Log.i(TAG, "Purged ${completed.size} completed transfers")
    return completed.size
}

/**
 * Одно ручное удаление из медиатеки: куски, принятая копия, ключ, превью
 * и строка истории. Сообщение в чате остаётся — карточка файла снова
 * сможет попросить байты у раздающих, если владелец сам не был единственным.
 * @return удалена ли строка (false — уже не было).
 */
suspend fun FileTransferRouter.deleteCompletedTransfer(transferId: String): Boolean {
    val row = transferDao.getTransfer(transferId) ?: return false
    runCatching { chunkStore.deleteTransfer(transferId) }
    runCatching { receivedStore.deleteTransfer(transferId) }
    deleteAssembledSent(transferId)
    runCatching { FileTransferKeyVault.deleteKey(appContext, transferId) }
    if (row.direction == "OUTGOING") deleteOutgoingPreview(transferId)
    transferDao.deleteTransfer(transferId)
    return true
}

/**
 * Принятый plaintext завершённой входящей передачи, если он физически на
 * телефоне. Без побочных эффектов ([FileTransferRouter.receivedFileFor] при
 * отсутствии файла просит байты у второго устройства — перечислению
 * медиатеки это не нужно).
 */
fun FileTransferRouter.presentReceivedFile(
    transfer: com.vladimir.messenger.data.local.entity.FileTransferEntity,
): java.io.File? {
    if (transfer.direction != "INCOMING" || transfer.state != "COMPLETE") return null
    return runCatching {
        receivedStore.receivedFile(transfer.transferId, transfer.displayName)
    }.getOrNull()
}

/** Каталог собранных из кусков полных копий своих отправленных передач. */
private fun FileTransferRouter.sentAssembledDir(): java.io.File =
    java.io.File(appContext.noBackupFilesDir, "file_sent/v1")

/** Убрать собранную копию (ручное удаление из медиатеки / очистка завершённых). */
internal fun FileTransferRouter.deleteAssembledSent(transferId: String) {
    if (!transferId.matches(Regex("^[0-9a-f]{32}$"))) return
    runCatching { java.io.File(sentAssembledDir(), transferId).delete() }
}

/**
 * Полный файл своей отправленной передачи, собранный из её кусков и ключа
 * хранилища (владелец, задача 36: «что я отправил — не должно удаляться»).
 * Раньше у отправленного на телефоне отправителя оставались только превью
 * и зашифрованные куски; куски после подтверждения не чистятся (чистка —
 * только у сторис и группового сида, где есть авторская копия). Сборка —
 * один раз: результат кэшируется в `file_sent/v1` и сверяется с sha256
 * строки передачи; не совпал или кусков не хватает — файла нет (null),
 * превью остаётся как раньше.
 */
suspend fun FileTransferRouter.assembledSentFile(
    transfer: com.vladimir.messenger.data.local.entity.FileTransferEntity,
): java.io.File? = withContext(Dispatchers.IO) {
    runCatching {
        val id = transfer.transferId
        if (!id.matches(Regex("^[0-9a-f]{32}$"))) return@runCatching null
        val dir = sentAssembledDir()
        val target = java.io.File(dir, id)
        if (target.isFile && target.length() == transfer.totalBytes) return@runCatching target
        if (transfer.chunkCount <= 0L || transfer.chunkSize <= 0) return@runCatching null
        if (chunkStore.storedChunkIndices(id).size.toLong() < transfer.chunkCount) {
            return@runCatching null
        }
        val manifest = chunkStore.readManifest(id) ?: return@runCatching null
        if (!dir.isDirectory) dir.mkdirs()
        val temp = java.io.File(dir, "$id.part")
        temp.delete()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var written = 0L
        var broken = false
        temp.outputStream().use { out ->
            var index = 0L
            while (index < transfer.chunkCount && !broken) {
                val ciphertext = chunkStore.readEncryptedChunk(id, index)
                if (ciphertext == null) {
                    broken = true
                    break
                }
                val plain = try {
                    keyVault.withExistingKey(id) { fileKey ->
                        crypto.decryptChunk(manifest, fileKey, index, ciphertext)
                    }
                } finally {
                    ciphertext.fill(0)
                }
                digest.update(plain)
                out.write(plain)
                written += plain.size
                plain.fill(0)
                index++
            }
            out.flush()
        }
        val hashOk = !broken && written == transfer.totalBytes &&
            (transfer.fileSha256.length != 64 ||
                digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) } == transfer.fileSha256.lowercase())
        if (!hashOk) {
            temp.delete()
            return@runCatching null
        }
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            temp.delete()
            return@runCatching null
        }
        target
    }.getOrNull()
}
