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
    val completed = transferDao.getCompleted()
    for (row in completed) {
        runCatching { chunkStore.deleteTransfer(row.transferId) }
        runCatching { receivedStore.deleteTransfer(row.transferId) }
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
