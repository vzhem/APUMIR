package com.vladimir.messenger.ui.screens.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.avatavideo.AvatarVideoWire
import com.vladimir.messenger.data.file.FileTransferRouter
import com.vladimir.messenger.data.file.assembledSentFile
import com.vladimir.messenger.data.file.STICKER_FILE_PREFIX
import com.vladimir.messenger.data.file.deleteCompletedTransfer
import com.vladimir.messenger.data.file.presentReceivedFile
import com.vladimir.messenger.data.group.GroupFileSwarm
import com.vladimir.messenger.data.group.copies
import com.vladimir.messenger.data.group.deleteAuthorCopy
import com.vladimir.messenger.data.group.previewThumb
import com.vladimir.messenger.data.local.dao.FileTransferDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import com.vladimir.messenger.data.local.entity.MessageEntity
import com.vladimir.messenger.util.GroupFileMarker
import com.vladimir.messenger.data.story.StoryVideoWire
import com.vladimir.messenger.data.update.ApkUpdate
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Что показываем в медиатеке: фото — сеткой, видео и файлы — списком. */
enum class LibraryKind { PHOTO, VIDEO, FILE }

/**
 * Один файл, который физически лежит на этом телефоне: принятая копия,
 * авторская копия группы или (для своих отправленных фото) превью.
 * Удаление — только руками владельца из медиатеки или старой кнопки
 * «очистить завершённые»; по сроку библиотека ничего не убирает.
 */
data class LibraryItem(
    val key: String,
    val title: String,
    /** Исходное имя файла (или короткий хэш, если имя не сохранилось). */
    val kind: LibraryKind,
    val sizeBytes: Long,
    val atMs: Long,
    val mediaType: String,
    /** Полный файл на телефоне, если есть: открывается сразу, без скачивания. */
    val openFile: File?,
    /** Миниатюра для списка: принятый файл, превью передачи или фото роя. */
    val thumbFile: File?,
    /** Строка передачи — для ручного удаления из медиатеки. */
    val transferId: String?,
    /** Группа и хэш авторской копии (для групповых файлов). */
    val groupId: String?,
    val groupSha256: String?,
    /**
     * Файл известен по визитке сообщения группы, но байтов на телефоне ещё
     * нет: открытие сначала просит файл у участников роя (задача 37).
     */
    val downloadable: Boolean = false,
)

data class MediaLibraryState(
    val loading: Boolean = true,
    val items: List<LibraryItem> = emptyList(),
    val deleting: Boolean = false,
)

/**
 * Медиатека телефона (владелец, 2026-12-27): «данные, которые уже в
 * приложении, должны открываться сразу, без повторного скачивания, а
 * лишнее — легко выбрать и удалить». Источники правды — строки
 * [FileTransferDao] плюс авторские копии роя файлов групп; всё, что сюда
 * попало, лежит на телефоне и живёт до ручного удаления владельцем.
 */
@HiltViewModel
class MediaLibraryViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val transferDao: FileTransferDao,
    private val messageDao: MessageDao,
    private val router: FileTransferRouter,
    private val groupFiles: GroupFileSwarm,
) : ViewModel() {

    /** Группа из маршрута; null — медиатека всего приложения. */
    val groupId: String? = savedStateHandle.get<String>("groupId")?.takeIf { it.isNotBlank() }

    /** Визитки по хэшу — для просьбы «скачать» из медиатеки группы. */
    private val markerRequests =
        java.util.concurrent.ConcurrentHashMap<String, Pair<MessageEntity, GroupFileMarker.Info>>()

    private val _state = MutableStateFlow(MediaLibraryState())
    val state = _state.asStateFlow()

    init {
        reload()
    }

    /**
     * Попросить файл группы у автора/соседей (тап по плитке без байтов):
     * рой докачает в фоне; по возвращении на экран медиатека перезагрузится
     * и файл откроется как обычный локальный.
     */
    fun requestGroupDownload(item: LibraryItem) {
        val sha = item.groupSha256 ?: return
        val (message, info) = markerRequests[sha] ?: return
        val gid = item.groupId ?: groupId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                groupFiles.request(gid, message.id, info, message.senderId, manual = true)
            }
        }
    }

    fun reload() {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(loading = true) }
            val items = runCatching { buildItems() }.getOrDefault(emptyList())
            _state.value = MediaLibraryState(loading = false, items = items)
        }
    }

    /** Ручное удаление выбранного владельцем: куски, копии, ключи, строки. */
    fun delete(items: List<LibraryItem>) {
        if (items.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(deleting = true) }
            for (item in items) {
                item.transferId?.let {
                    runCatching { router.deleteCompletedTransfer(it) }
                }
                val sha = item.groupSha256
                val gid = item.groupId
                if (sha != null && gid != null &&
                    runCatching { groupFiles.authorCopy(gid, sha) }.getOrNull() != null
                ) {
                    runCatching { groupFiles.deleteAuthorCopy(gid, sha) }
                }
            }
            _state.value = MediaLibraryState(loading = false, items = buildItems())
        }
    }

    private suspend fun buildItems(): List<LibraryItem> = withContext(Dispatchers.IO) {
        val rows = if (groupId != null) {
            transferDao.getForChatLimited(groupId, LIBRARY_ROW_LIMIT)
                .filter { it.state == "COMPLETE" || it.state == "SEEDING" }
        } else {
            transferDao.getLibraryRows()
        }
        val items = ArrayList<LibraryItem>()
        for (row in rows) {
            if (isServiceRow(row)) continue
            val received = router.presentReceivedFile(row)
            val author = if (row.fileSha256.length == 64) {
                runCatching { groupFiles.authorCopy(row.chatId, row.fileSha256) }.getOrNull()
            } else {
                null
            }
            val assembled = if (received == null && author == null) {
                // Своё отправленное: собираем полный файл из кусков и ключа
                // (один раз, дальше лежит готовый в file_sent/v1).
                runCatching { router.assembledSentFile(row) }.getOrNull()
            } else {
                null
            }
            val open = received ?: author ?: assembled
            val thumb = received
                ?: groupFiles.previewThumb(row.fileSha256)
                ?: author
                ?: router.previewFileFor(row)
            // Призрачную строку без единого байта на телефоне не показываем:
            // открывать нечего, удалять нечего. Раздачу роя (SEEDING) держим —
            // её куски могут понадобиться новичкам.
            if (open == null && thumb == null && row.state != "SEEDING") continue
            items += LibraryItem(
                key = "tr:" + row.transferId,
                title = row.displayName.ifBlank { row.fileSha256.take(8) },
                kind = kindOf(row.mediaType, row.displayName),
                sizeBytes = row.totalBytes,
                atMs = row.createdAtMs,
                mediaType = row.mediaType,
                openFile = open,
                thumbFile = thumb ?: open,
                transferId = row.transferId,
                groupId = row.chatId,
                groupSha256 = row.fileSha256.takeIf { it.length == 64 },
            )
        }
        // Авторские копии групп, у которых строку уже удалили старой очисткой:
        // файл на телефоне есть — владелец должен его видеть и решать сам.
        val covered = items.mapNotNull { item ->
            val sha = item.groupSha256
            val gid = item.groupId
            if (sha != null && gid != null) gid to sha else null
        }.toHashSet()
        for (entry in groupFiles.copies()) {
            if (groupId != null && entry.groupId != groupId) continue
            if (entry.groupId to entry.sha256 in covered) continue
            val file = groupFiles.authorCopy(entry.groupId, entry.sha256) ?: continue
            val thumb = groupFiles.previewThumb(entry.sha256)
            items += LibraryItem(
                key = "grp:" + entry.groupId + ":" + entry.sha256,
                title = entry.sha256.take(12),
                kind = if (thumb != null) LibraryKind.PHOTO else LibraryKind.FILE,
                sizeBytes = file.length(),
                atMs = entry.newestMs,
                mediaType = "",
                openFile = file,
                thumbFile = thumb ?: file,
                transferId = null,
                groupId = entry.groupId,
                groupSha256 = entry.sha256,
            )
        }
        // Визитки сообщений группы (задача 37): файлы, которые в группе
        // опубликовали, но целиком сюда не скачивали (или скачали давно, до
        // вечного хранения). Показываем все — с миниатюрой, если есть, или
        // значком; открытие без байтов попросит файл у участников роя.
        val gid = groupId
        if (gid != null) {
            // Строки без байтов (файл убрали до вечного хранения) заменяем
            // маркерными записями: они несут просьбу о скачивании из роя.
            items.removeAll { it.groupId == gid && it.groupSha256 != null && it.openFile == null }
            val coveredShas = items.mapNotNull { it.groupSha256 }.toHashSet()
            val markerMessages = runCatching {
                messageDao.getGroupFileMarkerMessages(gid, MARKER_MESSAGE_LIMIT)
            }.getOrDefault(emptyList())
            for (message in markerMessages) {
                val info = GroupFileMarker.parse(message.content) ?: continue
                if (!coveredShas.add(info.sha256)) continue
                markerRequests[info.sha256] = message to info
                val author = runCatching {
                    groupFiles.authorCopy(gid, info.sha256)
                }.getOrNull()
                val receivedRow = runCatching {
                    transferDao.getForFile(gid, info.sha256)
                }.getOrDefault(emptyList()).firstOrNull { it.state == "COMPLETE" }
                val received = receivedRow?.let { router.presentReceivedFile(it) }
                val open = received ?: author
                val thumb = open ?: groupFiles.previewThumb(info.sha256)
                items += LibraryItem(
                    key = "grpmsg:" + gid + ":" + info.sha256,
                    title = info.displayName,
                    kind = kindOf(info.mediaType, info.displayName),
                    sizeBytes = info.sizeBytes,
                    atMs = message.timestamp,
                    mediaType = info.mediaType,
                    openFile = open,
                    thumbFile = thumb,
                    transferId = receivedRow?.transferId,
                    groupId = gid,
                    groupSha256 = info.sha256,
                    downloadable = open == null,
                )
            }
        }
        items.sortedByDescending { it.atMs }
    }

    /** Служебные передачи (обновление, сторис, аватар, стикеры) — не медиатека владельца. */
    private fun isServiceRow(row: FileTransferEntity): Boolean =
        row.chatId == ApkUpdate.CHAT_ID ||
            StoryVideoWire.reserved(row.displayName) ||
            AvatarVideoWire.reserved(row.displayName) ||
            row.displayName.startsWith(STICKER_FILE_PREFIX)

    private fun kindOf(mediaType: String, displayName: String): LibraryKind {
        val type = mediaType.trim().lowercase()
        if (type.startsWith("image/")) return LibraryKind.PHOTO
        if (type.startsWith("video/")) return LibraryKind.VIDEO
        val ext = displayName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif" ->
                LibraryKind.PHOTO
            "mp4", "mov", "webm", "mkv", "3gp", "avi", "m4v" -> LibraryKind.VIDEO
            else -> LibraryKind.FILE
        }
    }

    private companion object {
        const val LIBRARY_ROW_LIMIT = 1000
        const val MARKER_MESSAGE_LIMIT = 500
    }
}
