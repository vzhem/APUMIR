package com.vladimir.messenger.ui.screens.saved

import com.vladimir.messenger.R
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.file.FileTransferRouter
import com.vladimir.messenger.data.local.dao.FileTransferDao
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import com.vladimir.messenger.data.local.entity.SavedItemEntity
import com.vladimir.messenger.data.repository.SavedItemsRepository
import com.vladimir.messenger.data.repository.forwardFriendUsernames
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.ui.components.ForwardKind
import com.vladimir.messenger.ui.components.ForwardTarget
import com.vladimir.messenger.ui.components.ForwardTopic
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SavedUiState(
    val items: List<SavedItemEntity> = emptyList(),
    val isLoading: Boolean = true,
    val message: String? = null,
    /** Файл, для которого человек выбирает, куда выгрузить. */
    val pendingExport: FileTransferEntity? = null,
    /** Локально добавленный файл - выгрузка наружу без передачи. */
    val pendingLocalExport: SavedItemEntity? = null,
    // ── Окно гифок (раунд 126): каталог и мои гифки ──
    val gifTab: String = "swarm",
    val myGifs: List<com.vladimir.messenger.data.gif.GifLibEntry> = emptyList(),
    val gifItems: List<com.vladimir.messenger.data.gif.GifItem> = emptyList(),
    val gifNext: String = "",
    val gifLoading: Boolean = false,
    val gifError: String? = null,
    /** Раунд 192: мягкая плашка, когда показываем сохранённые результаты. */
    val gifNotice: String? = null,
)

@HiltViewModel
class SavedViewModel @Inject constructor(
    private val repository: SavedItemsRepository,
    private val fileTransferDao: FileTransferDao,
    private val fileTransferRouter: FileTransferRouter,
    private val botApi: com.vladimir.messenger.service.BotApi,
    private val chatRepository: com.vladimir.messenger.data.repository.ChatRepository,
    private val groupRepository: GroupRepository,
    private val stickerLibrary: com.vladimir.messenger.data.sticker.StickerLibrary,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SavedUiState())
    val uiState: StateFlow<SavedUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.observeAll().collect { items ->
                // Раунд 187: закреплённое всегда сверху; среди закреплённых -
                // по времени закрепления, остальные - по времени сохранения.
                val sorted = items.sortedWith(
                    compareByDescending<SavedItemEntity> { it.isPinned }
                        .thenByDescending { if (it.isPinned) it.pinnedAtMs else it.savedAtMs },
                )
                _uiState.update { it.copy(items = sorted, isLoading = false) }
            }
        }
    }

    /** Раунд 187: закрепить/открепить запись - закреплённое всегда сверху. */
    fun togglePin(item: SavedItemEntity) {
        viewModelScope.launch {
            runCatching { repository.setPinned(item.id, !item.isPinned) }
        }
    }

    fun addNote(text: String) {
        viewModelScope.launch {
            repository.saveText(text)
        }
    }

    fun delete(id: String) {
        deleteItems(setOf(id))
    }

    fun deleteItems(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { id -> deleteSavedItem(id) }
            _uiState.update { it.copy(message = appContext.getString(R.string.sv_removed)) }
        }
    }

    fun clearAll() {
        deleteItems(_uiState.value.items.map { it.id }.toSet())
    }

    private suspend fun deleteSavedItem(id: String) {
        val item = repository.get(id)
        repository.delete(id)
        // Удаляется только локальная копия, принадлежащая записи. Полученные
        // файлы и исходные сообщения остаются на месте.
        if (item?.transferId?.startsWith("local:doc:") == true) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    java.io.File(java.io.File(appContext.filesDir, "saved_files"), item.transferId.removePrefix("local:doc:"))
                        .delete()
                }
            }
        }
    }

    private fun shareLocalFile(src: java.io.File, mediaType: String, displayName: String) {
        viewModelScope.launch {
            runCatching {
                val dir = java.io.File(appContext.cacheDir, "shared").apply { mkdirs() }
                val dst = java.io.File(dir, displayName.ifBlank { src.name })
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { src.copyTo(dst, overwrite = true) }
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    appContext, appContext.packageName + ".fileprovider", dst,
                )
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType(mediaType)
                    .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                appContext.startActivity(
                    android.content.Intent.createChooser(intent, appContext.getString(R.string.admin_share))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                _uiState.update { st -> st.copy(message = appContext.getString(R.string.sv_share_failed)) }
            }
        }
    }

    fun clearMessage() = _uiState.update { it.copy(message = null) }

    /**
     * Картинка для плитки. Файл ищется по transferId: в самой записи избранного
     * пути нет, иначе она сломалась бы при переносе хранилища.
     */
    suspend fun previewFor(item: SavedItemEntity): java.io.File? {
        if (item.transferId?.startsWith("local:") == true) return localFileOf(item)
        val transfer = transferOf(item) ?: return null
        return fileTransferRouter.previewFileFor(transfer)
    }

    /** Отдать файл (или сохранённый пост с фотографиями) системному меню «Поделиться». */
    fun share(item: SavedItemEntity) {
        if (item.kind != SavedItemsRepository.KIND_FILE) {
            sharePost(item)
            return
        }
        viewModelScope.launch {
            val localSrc = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { localFileOf(item) }
            if (localSrc != null) {
                shareLocalFile(localSrc, item.mediaType.ifBlank { "application/octet-stream" }, item.fileName)
                return@launch
            }
            val transfer = transferOf(item)
            if (transfer == null) {
                _uiState.update { it.copy(message = appContext.getString(R.string.sv_file_gone)) }
                return@launch
            }
            val src = fileTransferRouter.receivedFileFor(transfer)
            if (src == null) {
                _uiState.update { it.copy(message = appContext.getString(R.string.sv_file_gone)) }
                return@launch
            }
            runCatching {
                val dir = java.io.File(appContext.cacheDir, "shared").apply { mkdirs() }
                val dst = java.io.File(dir, transfer.displayName)
                src.copyTo(dst, overwrite = true)
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    appContext, appContext.packageName + ".fileprovider", dst,
                )
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType(transfer.mediaType)
                    .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                appContext.startActivity(
                    android.content.Intent.createChooser(intent, appContext.getString(R.string.admin_share))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                _uiState.update { st -> st.copy(message = appContext.getString(R.string.sv_share_failed)) }
            }
        }
    }

    suspend fun forwardTargets(): List<ForwardTarget> {
        val nicks = chatRepository.forwardFriendUsernames()
        val friends = chatRepository.forwardFriends().map {
            ForwardTarget(ForwardKind.FRIEND, it.id, it.contactName, subtitle = nicks[it.contactId].orEmpty())
        }
        val groups = groupRepository.forwardGroups().map {
            ForwardTarget(ForwardKind.GROUP, it.id, it.title, it.isChannel)
        }
        return friends + groups
    }

    suspend fun forwardTopics(groupId: String): List<ForwardTopic> =
        groupRepository.forwardTopics(groupId).map { ForwardTopic(it.id, it.name, it.iconEmoji) }

    fun forwardSavedItems(items: List<SavedItemEntity>, target: ForwardTarget) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            var success = true
            items.forEach { item ->
                if (item.text.isBlank()) return@forEach
                val label = item.sourceTitle.ifBlank { appContext.getString(R.string.chat_saved) }
                val body = com.vladimir.messenger.util.ForwardMarker.buildBody(
                    isGroup = target.kind != ForwardKind.FRIEND,
                    id = if (target.kind == ForwardKind.FRIEND) "" else target.id,
                    topicId = target.topicId.orEmpty(),
                    label = label,
                    text = item.text,
                    isChannel = target.isChannel,
                )
                val result = if (target.kind == ForwardKind.FRIEND) {
                    chatRepository.sendMessage(target.id, "", body)
                } else {
                    groupRepository.sendMessage(target.id, target.topicId.orEmpty(), body)
                }
                if (result.isFailure) success = false
            }
            _uiState.update {
                it.copy(message = appContext.getString(if (success) R.string.sv_forwarded else R.string.toast_forward_failed))
            }
        }
    }

    /** Share/forward a selection as one Android share payload, not one chooser per row. */
    fun share(items: List<SavedItemEntity>) {
        when (items.size) {
            0 -> return
            1 -> share(items.first())
            else -> viewModelScope.launch { shareSelection(items) }
        }
    }

    private suspend fun shareSelection(items: List<SavedItemEntity>) {
        val streams = arrayListOf<android.net.Uri>()
        val captions = mutableListOf<String>()
        runCatching {
            items.forEach { item ->
                if (item.kind == SavedItemsRepository.KIND_FILE) {
                    val source = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        localFileOf(item) ?: transferOf(item)?.let { fileTransferRouter.receivedFileFor(it) }
                    }
                    if (source != null && source.isFile) {
                        val dir = java.io.File(appContext.cacheDir, "shared").apply { mkdirs() }
                        val safeName = item.fileName.substringAfterLast('/').ifBlank { "saved_${item.id}" }
                        val copy = java.io.File(dir, "${item.id}_$safeName")
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            source.copyTo(copy, overwrite = true)
                        }
                        streams += androidx.core.content.FileProvider.getUriForFile(
                            appContext, appContext.packageName + ".fileprovider", copy,
                        )
                    } else if (item.text.isNotBlank()) captions += item.text
                } else {
                    if (item.photos.isNotBlank()) {
                        val photoUri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                com.vladimir.messenger.util.PhotoShare.writeShareImage(appContext, item.photoList(), item.id)
                            }.getOrNull()
                        }
                        if (photoUri != null) streams += photoUri
                    }
                    if (item.text.isNotBlank()) captions += item.text
                }
            }
            val intent = when {
                streams.isNotEmpty() -> android.content.Intent(
                    if (streams.size > 1) android.content.Intent.ACTION_SEND_MULTIPLE else android.content.Intent.ACTION_SEND,
                ).setType(if (streams.size > 1) "*/*" else "*/*").apply {
                    if (streams.size > 1) putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, streams)
                    else putExtra(android.content.Intent.EXTRA_STREAM, streams.first())
                    if (captions.isNotEmpty()) putExtra(android.content.Intent.EXTRA_TEXT, captions.joinToString("\n\n"))
                    val clip = android.content.ClipData.newUri(appContext.contentResolver, "Saved items", streams.first())
                    streams.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
                    clipData = clip
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                captions.isNotEmpty() -> android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_TEXT, captions.joinToString("\n\n"))
                else -> {
                    _uiState.update { it.copy(message = appContext.getString(R.string.sv_nothing_share)) }
                    return
                }
            }
            appContext.startActivity(
                android.content.Intent.createChooser(intent, appContext.getString(R.string.sv_forward_selected))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            _uiState.update { state -> state.copy(message = appContext.getString(R.string.sv_share_failed)) }
        }
    }

    /**
     * Сохранённый пост канала одним сообщением: картинка (одно фото или сетка
     * из всех) с текстом подписью; без фото - просто текст. Ссылки на пост у
     * записи нет, поэтому подпись - только текст (см. PhotoShare).
     */
    private fun sharePost(item: SavedItemEntity) {
        viewModelScope.launch {
            val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    com.vladimir.messenger.util.PhotoShare.writeShareImage(appContext, item.photoList(), item.id)
                }.getOrNull()
            }
            com.vladimir.messenger.util.PhotoShare.copyToClipboard(appContext, appContext.getString(R.string.chv_post_clip_label), item.text)
            val intent = when {
                uri != null -> com.vladimir.messenger.util.PhotoShare.buildImageIntent(
                    uri,
                    com.vladimir.messenger.util.PhotoShare.captionFor(item.text, link = null),
                )
                item.text.isNotBlank() -> com.vladimir.messenger.util.PhotoShare.buildTextIntent(item.text)
                else -> {
                    _uiState.update { st -> st.copy(message = appContext.getString(R.string.sv_nothing_share)) }
                    return@launch
                }
            }
            if (!com.vladimir.messenger.util.PhotoShare.open(appContext, intent, appContext.getString(R.string.admin_share))) {
                _uiState.update { st -> st.copy(message = appContext.getString(R.string.sv_share_failed)) }
            }
        }
    }

    /** Человек нажал «Сохранить в телефон» - спрашиваем, куда. */
    fun requestExport(item: SavedItemEntity) {
        viewModelScope.launch {
            if (item.transferId?.startsWith("local:") == true) {
                if (localFileOf(item) == null) {
                    _uiState.update { it.copy(message = appContext.getString(R.string.sv_file_gone)) }
                } else {
                    _uiState.update { it.copy(pendingLocalExport = item) }
                }
                return@launch
            }
            val transfer = transferOf(item)
            if (transfer == null) {
                _uiState.update { it.copy(message = appContext.getString(R.string.sv_file_gone)) }
                return@launch
            }
            _uiState.update { it.copy(pendingExport = transfer) }
        }
    }

    fun onExportTargetPicked(target: android.net.Uri?) {
        val localItem = _uiState.value.pendingLocalExport
        if (localItem != null) {
            _uiState.update { it.copy(pendingLocalExport = null) }
            if (target == null) return
            viewModelScope.launch {
                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        val src = localFileOf(localItem) ?: return@withContext false
                        appContext.contentResolver.openOutputStream(target)?.use { out ->
                            src.inputStream().use { it.copyTo(out) }
                        } ?: false
                        true
                    }.getOrDefault(false)
                }
                _uiState.update {
                    it.copy(message = if (ok) appContext.getString(R.string.sv_saved_as, localItem.fileName) else appContext.getString(R.string.sv_save_failed))
                }
            }
            return
        }
        val transfer = _uiState.value.pendingExport
        _uiState.update { it.copy(pendingExport = null) }
        if (target == null || transfer == null) return
        viewModelScope.launch {
            val ok = runCatching { fileTransferRouter.exportReceivedFile(transfer, target) }
                .getOrDefault(false)
            _uiState.update {
                it.copy(
                    message = if (ok) {
                        appContext.getString(R.string.sv_saved_as, transfer.displayName)
                    } else {
                        appContext.getString(R.string.sv_save_failed)
                    },
                )
            }
        }
    }

    private suspend fun transferOf(item: SavedItemEntity): FileTransferEntity? {
        val id = item.transferId ?: return null
        if (id.startsWith("local:")) return null
        return runCatching { fileTransferDao.getTransfer(id) }.getOrNull()
    }

    // ── Раунд 126: добавляем в избранное сами ───────────────────────────

    /** Файл локальной записи: «local:gif:<sha>» - из библиотеки гифок, «local:doc:<имя>» - своя копия. */
    private fun localFileOf(item: SavedItemEntity): java.io.File? {
        val ref = item.transferId ?: return null
        return when {
            ref.startsWith("local:gif:") ->
                com.vladimir.messenger.data.gif.GifLibrary.gifFile(appContext, ref.removePrefix("local:gif:"))
                    ?.takeIf { it.isFile }
            ref.startsWith("local:doc:") ->
                java.io.File(java.io.File(appContext.filesDir, "saved_files"), ref.removePrefix("local:doc:"))
                    .takeIf { it.isFile }
            ref.startsWith("local:stk:") ->
                stickerLibrary.fileOf(ref.removePrefix("local:stk:"))
            else -> null
        }
    }

    /** Раунд 163: мои стикеры - для выбора в «Добавить в избранное». */
    fun stickersOnce(onLoaded: (List<com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry>) -> Unit) {
        viewModelScope.launch {
            val list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    stickerLibrary.all().sortedByDescending { it.atMs }
                }.getOrDefault(emptyList())
            }
            onLoaded(list)
        }
    }

    /** Раунд 164: свой стикер (.webp/.png/.jpg/.gif) - в библиотеку. */
    fun addStickerFromUri(uri: android.net.Uri, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { stickerLibrary.add(uri) }.getOrNull()
            }
            // Раунд 167: добавленный стикер сразу объявляется рою - у
            // абонентов он появится в «Из сети» без ожидания.
            if (ok != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { stickerLibrary.syncWithSwarm(chatRepository, force = true) }
                }
            }
            _uiState.update {
                it.copy(
                    message = if (ok != null) appContext.getString(R.string.sv_sticker_lib)
                    else appContext.getString(R.string.sv_sticker_failed)
                )
            }
            onDone()
        }
    }

    /**
     * Раунд 164: альбом стикеров архивом .zip - в библиотеку все картинки
     * (webp/png/jpg/gif/bmp; видео-webm пропускаем). Дубли по sha не пишутся.
     */
    fun addStickersFromZip(uri: android.net.Uri, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val summary = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                // Раунд 165: общая логика импорта в библиотеке стикеров.
                runCatching { stickerLibrary.addZip(uri) }.getOrNull()
            }
            // Раунд 167: альбом добавлен - сразу объявить каталог рою.
            if ((summary?.first ?: 0) > 0) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { stickerLibrary.syncWithSwarm(chatRepository, force = true) }
                }
            }
            _uiState.update {
                val text = if (summary == null) {
                    appContext.getString(R.string.sv_archive_open_failed)
                } else {
                    appContext.getString(R.string.sv_stickers_added, summary.first, summary.second)
                }
                it.copy(message = text)
            }
            onDone()
        }
    }

    /** Раунд 163: стикер из библиотеки - в избранное (файл остаётся в ней). */
    fun addSticker(entry: com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry) {
        viewModelScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    // Раунд 170: видео-стикер webm сохраняется со своим типом.
                    val webm = com.vladimir.messenger.data.sticker.StickerLibrary
                        .isWebmFile(entry.file)
                    val result = repository.saveLocalFile(
                        fileName = if (webm) {
                            "стикер_${entry.sha256.take(8)}.webm"
                        } else {
                            "стикер_${entry.sha256.take(8)}.webp"
                        },
                        mediaType = if (webm) "video/webm" else "image/webp",
                        sizeBytes = entry.file.length(),
                        storageRef = "local:stk:" + entry.sha256,
                        sourceTitle = appContext.getString(R.string.saved_source_stickers),
                    )
                    result == com.vladimir.messenger.data.repository.SaveResult.Saved ||
                        result == com.vladimir.messenger.data.repository.SaveResult.AlreadySaved
                }.getOrDefault(false)
            }
            _uiState.update {
                it.copy(message = if (ok) appContext.getString(R.string.sv_sticker_fav) else appContext.getString(R.string.sv_sticker_failed))
            }
        }
    }

    /** Файл, который человек выбрал в хранилище телефона: копия в saved_files. */
    fun addLocalFile(uri: android.net.Uri) {
        viewModelScope.launch {
            val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val resolver = appContext.contentResolver
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: return@withContext null
                    if (bytes.isEmpty() || bytes.size > 200L * 1024 * 1024) return@withContext null
                    val name = queryDisplayName(resolver, uri) ?: "файл_${System.currentTimeMillis() / 1000}"
                    val dir = java.io.File(appContext.filesDir, "saved_files").apply { mkdirs() }
                    val safe = name.replace(Regex("[^A-Za-zА-Яа-я0-9._ -]"), "_")
                    val disk = java.io.File(dir, java.util.UUID.randomUUID().toString().take(8) + "_" + safe)
                    disk.writeBytes(bytes)
                    val mediaType = resolver.getType(uri) ?: "application/octet-stream"
                    val result = repository.saveLocalFile(
                        fileName = name,
                        mediaType = mediaType,
                        sizeBytes = bytes.size.toLong(),
                        storageRef = "local:doc:" + disk.name,
                        sourceTitle = appContext.getString(R.string.saved_source_from_phone),
                    )
                    if (result == com.vladimir.messenger.data.repository.SaveResult.Saved) name else null
                }.getOrNull()
            }
            _uiState.update {
                it.copy(
                    message = when {
                        saved != null -> appContext.getString(R.string.sv_added_fav, saved)
                        else -> appContext.getString(R.string.sv_add_file_failed)
                    },
                )
            }
        }
    }

    /** Гифка из хранилища телефона: в библиотеку (и в каталог сети) + в избранное. */
    fun addOwnGif(uri: android.net.Uri) {
        viewModelScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: return@withContext false
                    if (bytes.isEmpty() || bytes.size > 30 * 1024 * 1024) return@withContext false
                    val name = queryDisplayName(appContext.contentResolver, uri)
                        ?: "своя_${System.currentTimeMillis() / 1000}.gif"
                    val added = com.vladimir.messenger.data.gif.GifLibrary.add(
                        appContext, bytes, null, "своя", name,
                    ) ?: return@withContext false
                    favoriteLibraryGif(added, appContext.getString(R.string.saved_source_from_phone))
                }.getOrDefault(false)
            }
            _uiState.update {
                it.copy(message = if (ok) appContext.getString(R.string.sv_gif_fav_net) else appContext.getString(R.string.sv_gif_too_big))
            }
        }
    }

    /** Гифка из внешнего каталога: скачиваем, селим в библиотеку, в избранное. */
    fun addCatalogGif(item: com.vladimir.messenger.data.gif.GifItem) {
        viewModelScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    // Уже в библиотеке (качали раньше) - просто в избранное.
                    val sha = com.vladimir.messenger.data.gif.GifLibrary.shaForGiphyId(appContext, item.id)
                    val entry = if (sha != null) {
                        com.vladimir.messenger.data.gif.GifLibrary.bySha(appContext, sha)
                    } else {
                        val bytes = botApi.downloadGif(item.gif) ?: return@runCatching false
                        com.vladimir.messenger.data.gif.GifLibrary.add(appContext, bytes, item.id, "каталог", null)
                    } ?: return@runCatching false
                    favoriteLibraryGif(entry, appContext.getString(R.string.saved_source_from_catalog))
                }.getOrDefault(false)
            }
            _uiState.update {
                it.copy(message = if (ok) appContext.getString(R.string.sv_gif_fav) else appContext.getString(R.string.sv_gif_download_failed))
            }
        }
    }

    /** Моя гифка (уже лежит в библиотеке) - в избранное. */
    fun addLibraryGif(entry: com.vladimir.messenger.data.gif.GifLibEntry) {
        viewModelScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { favoriteLibraryGif(entry, appContext.getString(R.string.saved_source_my_gifs)) }.getOrDefault(false)
            }
            _uiState.update {
                it.copy(message = if (ok) appContext.getString(R.string.sv_already) else appContext.getString(R.string.sv_add_failed))
            }
        }
    }

    private suspend fun favoriteLibraryGif(
        entry: com.vladimir.messenger.data.gif.GifLibEntry,
        source: String,
    ): Boolean {
        val result = repository.saveLocalFile(
            fileName = entry.displayName.ifBlank { "gif_${entry.sha256.take(8)}.gif" },
            mediaType = "image/gif",
            sizeBytes = entry.sizeBytes,
            storageRef = "local:gif:" + entry.sha256,
            sourceTitle = source,
        )
        if (result == com.vladimir.messenger.data.repository.SaveResult.Saved) {
            // Заодно гифка объявляется в каталоге сети.
            runCatching {
                com.vladimir.messenger.data.gif.GifLibrary.syncWithSwarm(appContext, chatRepository, force = false)
            }
            return true
        }
        return result == com.vladimir.messenger.data.repository.SaveResult.AlreadySaved
    }

    private fun queryDisplayName(resolver: android.content.ContentResolver, uri: android.net.Uri): String? =
        runCatching {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        }.getOrNull()

    // ── Окно гифок: поиск и мои гифки ────────────────────────────────────

    fun onGifCatalogOpened() {
        viewModelScope.launch {
            val my = runCatching {
                com.vladimir.messenger.data.gif.GifLibrary.entries(appContext)
            }.getOrDefault(emptyList())
            _uiState.update { it.copy(myGifs = my) }
        }
    }

    fun setGifTab(tab: String) {
        _uiState.update { it.copy(gifTab = tab) }
    }

    fun searchGifs(query: String, more: Boolean = false) {
        if (_uiState.value.gifLoading) return
        _uiState.update {
            it.copy(
                gifLoading = true,
                gifError = null,
                gifItems = if (more) it.gifItems else emptyList(),
            )
        }
        viewModelScope.launch {
            val result = runCatching { botApi.gifSearch(query, if (more) _uiState.value.gifNext else "") }
                .getOrNull()
            // Раунд 192: успех первой страницы - в кэш (файл), чтобы при
            // недоступном сервере каталог продолжал работать сохранённым.
            if (result != null && !more) {
                com.vladimir.messenger.data.gif.GifSearchCache.save(
                    appContext, query, result.first, result.second,
                )
            }
            _uiState.update { state ->
                if (result == null) {
                    // Сервер недоступен (лимит/сеть): показываем сохранённое.
                    val cached = if (more) null
                    else runCatching {
                        com.vladimir.messenger.data.gif.GifSearchCache.load(appContext, query)
                    }.getOrNull()
                    when {
                        cached != null -> state.copy(
                            gifLoading = false,
                            gifError = null,
                            gifNotice = appContext.getString(R.string.gif_server_busy) + " " +
                                appContext.getString(R.string.sv_download_send_hint),
                            gifItems = cached.first,
                            gifNext = "",
                        )
                        more -> state.copy(
                            gifLoading = false,
                            gifError = null,
                            gifNotice = appContext.getString(R.string.cd_gif_more_unavailable),
                            gifNext = "",
                        )
                        else -> state.copy(
                            gifLoading = false,
                            gifError = appContext.getString(R.string.sv_gif_catalog_down),
                        )
                    }
                } else {
                    val (items, next) = result
                    if (items.isEmpty() && state.gifItems.isEmpty()) {
                        state.copy(gifLoading = false, gifError = appContext.getString(R.string.sv_gif_nothing))
                    } else {
                        state.copy(
                            gifLoading = false,
                            gifError = null,
                            gifNotice = null,
                            gifItems = (state.gifItems + items).distinctBy { it.id },
                            gifNext = next,
                        )
                    }
                }
            }
        }
    }

    fun closeGifCatalog() {
        _uiState.update { it.copy(gifItems = emptyList(), gifNext = "", gifError = null, gifNotice = null) }
    }
}
