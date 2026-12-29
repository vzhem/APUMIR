package com.vladimir.messenger.data.group

import java.io.File

/**
 * Доступы роя для медиатеки владельца: вынесено из [GroupFileSwarm]
 * (потолок строк god-файла). Расширения того же пакета зовутся как
 * прежние методы роя.
 */

/** Миниатюра фото по хэшу, если уже сгенерирована (медиатека). */
fun GroupFileSwarm.previewThumb(sha256: String): File? = previewStore.file(sha256)

/**
 * Ручное удаление авторской копии из медиатеки владельца: файл и его
 * миниатюра. Строку передачи убирает роутер, сообщение в теме остаётся.
 */
fun GroupFileSwarm.deleteAuthorCopy(groupId: String, sha256: String): Boolean {
    previewStore.delete(sha256)
    return store.delete(groupId, sha256)
}

/** Все авторские копии роя по группам (медиатека: что лежит на телефоне). */
fun GroupFileSwarm.copies(): List<com.vladimir.messenger.data.group.GroupFileStore.Entry> =
    store.entries()
