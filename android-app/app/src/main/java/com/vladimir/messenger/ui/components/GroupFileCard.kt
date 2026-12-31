package com.vladimir.messenger.ui.components

import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
// =============================================================================
// GROUPFILECARD.KT - карточка файла сообщества (рой, этапы 9-10)
// =============================================================================
// Одна и та же карточка в пузыре сообщения группы (GroupChatScreen) и под
// постом канала (ChannelScreen): имя, размер, ход приёма, «Скачать»,
// «Спросить у другого», «Сохранить в папку», «Поделиться»; у автора -
// сколько участников уже получили файл. Состояние собирает экран
// (FileCardState.of), здесь только рисование.
// =============================================================================

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image as ImageIcon
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MoreVert
import com.vladimir.messenger.util.VoiceNote
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.data.group.GroupFileSwarm
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import com.vladimir.messenger.util.GroupFileMarker

/** Что карточка файла (этап 9) знает о файле и его передаче на этом телефоне. */
data class FileCardState(
    val info: GroupFileMarker.Info,
    /** Моя входящая передача этого файла или null, если ещё не просил. */
    val transfer: FileTransferEntity?,
    /** Просьба ушла, передачи ещё нет. */
    val pending: Boolean,
    /** Приём начался, но куски давно не приходят: раздающий пропал. */
    val stalled: Boolean,
    /** Скольким участникам я (автор) уже отдал файл целиком. */
    val seeded: Int,
    /** Картинка: принятая копия или моя авторская. */
    val previewFile: java.io.File?,
    val onDownload: () -> Unit,
    val onSave: (() -> Unit)?,
    val onShare: (() -> Unit)?,
    /** Раунд 124: файл (гифка) уже принят - можно в избранное. */
    val onFavorite: (() -> Unit)? = null,
    /** Файл мой (я автор): карточка без «Скачать», со счётчиком получивших. */
    val isFromMe: Boolean = false,
) {
    companion object {
        /**
         * Собрать состояние карточки из передач чата ([transfers]) и списка
         * просьб ([pendingKeys]). Одна логика для группы и канала: моя
         * входящая - готовая, иначе самая живая (после смены сида строк
         * может быть две), иначе хоть какая-то.
         */
        fun of(
            chatId: String,
            info: GroupFileMarker.Info,
            isFromMe: Boolean,
            transfers: List<FileTransferEntity>,
            pendingKeys: Set<String>,
            receivedFileFor: (FileTransferEntity) -> java.io.File?,
            authorCopyFor: (sha256: String) -> java.io.File?,
            onDownload: () -> Unit,
            onSave: (displayName: String, file: java.io.File) -> Unit,
            onShare: (file: java.io.File) -> Unit,
            /** Раунд 124: добавить файл в избранное (когда он принят). */
            onFavorite: ((FileTransferEntity) -> Unit)? = null,
            nowMs: Long = System.currentTimeMillis(),
            /** Скольким участникам отдана общая копия (K2): у автора строки COMPLETE на каждого больше нет. */
            servedCount: Int = 0,
            /**
             * Миниатюра статичной картинки по sha256 (и принятой передаче,
             * если есть): полный файл мог уже уйти по сроку передачи, а
             * картина в пузыре обязана жить дольше (владелец 2026-12-27).
             * Побочный эффект разрешён: ленивая генерация в фоне.
             */
            previewThumbFor: (String, FileTransferEntity?) -> java.io.File? = { _, _ -> null },
        ): FileCardState {
            val mine = transfers.filter { it.fileSha256 == info.sha256 }
            val transfer = mine.firstOrNull { it.direction == "INCOMING" && it.state == "COMPLETE" }
                ?: mine.filter { it.direction == "INCOMING" && it.state != "FAILED" }.maxByOrNull { it.updatedAtMs }
                ?: mine.lastOrNull { it.direction == "INCOMING" }
            val complete = transfer != null && transfer.state == "COMPLETE"
            val stalled = transfer != null && !complete && transfer.state != "FAILED" &&
                nowMs - transfer.updatedAtMs >= GroupFileSwarm.STALL_MS
            // Файл у меня: принятая копия или моя авторская.
            val localFile = when {
                complete -> receivedFileFor(transfer!!)
                isFromMe -> authorCopyFor(info.sha256)
                else -> null
            }?.takeIf { it.isFile }
            // Ленивая миниатюра: просим, пока полный файл ещё жив (генерация
            // фоновая, один раз на хэш), чтобы после уборки копий картинка
            // в пузыре не превращалась в имя файла.
            val thumb = if (GroupFileMarker.isStaticImage(info)) {
                previewThumbFor(info.sha256, transfer)
            } else {
                null
            }
            val shareableFile = localFile ?: thumb // задача 79: полный файл мог уйти по сроку — делиться/сохранять можно превью
            return FileCardState(
                info = info,
                transfer = transfer,
                pending = GroupFileMarker.key(chatId, info.sha256) in pendingKeys,
                stalled = stalled,
                seeded = if (isFromMe) mine.count { it.direction == "OUTGOING" && it.state == "COMPLETE" } + servedCount else 0,
                // Раунд 170: у стикеров (в т.ч. webm) картинка есть всегда.
                previewFile = localFile?.takeIf {
                    info.mediaType.startsWith("image/") ||
                        com.vladimir.messenger.util.VideoNote.isVideoNote(info.displayName) ||
                        GroupFileMarker.isGif(info) ||
                        GroupFileMarker.isSticker(info)
                } ?: thumb,
                onDownload = onDownload,
                onSave = shareableFile?.let { file ->
                    { onSave(info.displayName, file) }
                },
                onShare = shareableFile?.let { f -> { onShare(f) } },
                onFavorite = if (complete && onFavorite != null) {
                    { onFavorite(transfer!!) }
                } else {
                    null
                },
                isFromMe = isFromMe,
            )
        }
    }
}

/**
 * Карточка файла (рой, этап 9): имя, размер, ход приёма и кнопки
 * «Скачать» / «Сохранить в папку» / «Поделиться». У автора - сколько
 * участников уже получили файл.
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun GroupFileCard(
    state: FileCardState,
    isFromMe: Boolean,
    modifier: Modifier = Modifier,
    /** Horizontal padding outside this card but inside a containing message bubble. */
    edgeToEdgeInset: Dp = 0.dp,
    /** Долгое нажатие на картинку: реакции/меню пузыря (групповой чат). */
    onLongPress: (() -> Unit)? = null,
    /**
     * Раунд 211: действия СООБЩЕНИЯ для меню точек («Поделиться в APU»,
     * реакция, закрепить, удалить). Рисуются после файловых - владелец:
     * в точках должен быть весь функционал, как у текстовых пузырей.
     */
    messageActions: List<ApuAction> = emptyList(),
    /**
     * Задача 83: false - переданный список уже полный (включая файл,
     * «Сохранить»/«Поделиться»): карточка не добавляет свои пункты сверху,
     * чтобы меню точек было ровно тем же, что долгое нажатие на пузырь.
     */
    prependFileActions: Boolean = true,
    /** Задача 83: тап по превью ведёт не в просмотр, а к источнику (null - просмотр). */
    onPreviewClick: (() -> Unit)? = null,
) {
    val info = state.info
    val videoNote = remember(info.displayName) { com.vladimir.messenger.util.VideoNote.isVideoNote(info.displayName) }
    val voiceFile = state.previewFile
    if (videoNote && voiceFile != null) {
        VideoNoteBubble(file = voiceFile, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), onLongPress = onLongPress)
        return
    }
    // Голосовое (имя файла несёт волну) играем прямо в карточке; нужна локальная копия.
    val voiceInfo = remember(info.displayName) { VoiceNote.parse(info.displayName) }
    if (voiceInfo != null && voiceFile != null) {
        VoiceFileCard(
            state = state,
            file = voiceFile,
            info = voiceInfo,
            isFromMe = isFromMe,
            messageActions = messageActions,
            onLongPress = onLongPress,
        )
        return
    }
    val transfer = state.transfer
    val complete = transfer != null && transfer.direction == "INCOMING" && transfer.state == "COMPLETE"
    val previewPath = state.previewFile?.absolutePath
    var previewBitmap by remember(previewPath) {
        mutableStateOf(AvatarBitmaps.cachedFile(previewPath, sampleSize = 2))
    }
    LaunchedEffect(previewPath) {
        if (previewBitmap == null && previewPath != null) {
            previewBitmap = AvatarBitmaps.loadFile(previewPath, sampleSize = 2)
        }
    }
    var showFull by remember(previewPath) { mutableStateOf(false) }
    // Раунд 172: стикер увеличивается с продолжающейся анимацией.
    if (showFull && previewPath != null) {
        if (GroupFileMarker.isSticker(info)) {
            StickerViewer(
                file = java.io.File(previewPath),
                onDismiss = { showFull = false },
            )
        } else if (!com.vladimir.messenger.data.sticker.StickerLibrary
            .isWebmFile(java.io.File(previewPath))
        ) {
            PhotoViewer(
                photos = listOf(PhotoSource.File(previewPath)),
                onDismiss = { showFull = false },
            )
        }
    }
    // Раунд 168: Box-обёртка - в правом верхнем углу карточки живут
    // «три точки» действий (владелец: прежние кнопки под стикером
    // не помещались и рвались посреди слова).
    var showActions by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .padding(top = 6.dp)
            .fillMaxWidth(),
    ) {
    // Раунд 169: стикер парит в чате - без подложки, скруглений и полей
    // карточки (владелец: «без лишних рамок и фонов»).
    // Раунд 170: webm-стикеры тоже парят (StickerAnimated рисует покадрово).
    val stickerFloating = GroupFileMarker.isSticker(info) && previewPath != null
    val hasImagePreview = previewBitmap != null ||
        ((GroupFileMarker.isAnimatedImage(info) || GroupFileMarker.isSticker(info)) && previewPath != null)
    // В сообщении файл не должен создавать вторую карточку внутри пузыря:
    // иначе изображение упирается во внутреннюю подложку и оставляет поля.
    val mediaEdgeToEdge = edgeToEdgeInset > 0.dp && hasImagePreview
    val messenger = com.vladimir.messenger.ui.theme.LocalMessengerColors.current
    val fileTextColor = if (stickerFloating) MaterialTheme.colorScheme.onBackground
        else if (isFromMe) messenger.messageBubbleOwnText else messenger.messageBubbleOtherText
    Column(
        modifier = Modifier
            .then(
                if (stickerFloating || mediaEdgeToEdge) Modifier
                else Modifier.apuBubbleSurface(color = if (isFromMe) messenger.messageBubbleOwn else messenger.messageBubbleOther)
            )
            .padding(if (stickerFloating || mediaEdgeToEdge) 0.dp else 8.dp)
            // Удержание где угодно на карточке (в т.ч. на строке «имя / Скачать»,
            // пока стикер не загружен) открывает меню сообщения.
            .then(
                if (onLongPress != null) Modifier.combinedClickable(onClick = {}, onLongClick = onLongPress)
                else Modifier
            ),
    ) {
        val bitmap = previewBitmap
        if ((GroupFileMarker.isAnimatedImage(info) || GroupFileMarker.isSticker(info)) &&
            previewPath != null
        ) {
            // Раунд 170: гифки/webp крутит Coil, webm-стикеры - покадрово.
            // Задача 77: ящик по пропорциям кадра — большое и целиком.
            val animAspect = remember(previewPath) { fileAspectRatio(java.io.File(previewPath)) }
            StickerAnimated(
                file = java.io.File(previewPath),
                contentDescription = info.displayName,
                contentScale = ContentScale.Fit, // задача 76: фото целиком в пузыре, без обрезки
                modifier = Modifier
                    .fillMaxWidth()
                    .edgeToEdgeInBubble(edgeToEdgeInset + if (stickerFloating || mediaEdgeToEdge) 0.dp else 8.dp)
                    .photoBubbleSize(animAspect) // задача 77: по пропорциям кадра
                    .then(if (stickerFloating) Modifier else Modifier.clip(RoundedCornerShape(8.dp)))
                    .combinedClickable(
                        onClick = { if (onPreviewClick != null) onPreviewClick.invoke() else showFull = true },
                        onLongClick = onLongPress,
                    ),
            )
            Spacer(Modifier.height(6.dp))
        } else if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = info.displayName,
                contentScale = ContentScale.Fit, // задача 76: фото целиком в пузыре, без обрезки
                modifier = Modifier
                    .fillMaxWidth()
                    .edgeToEdgeInBubble(edgeToEdgeInset + if (stickerFloating || mediaEdgeToEdge) 0.dp else 8.dp)
                    .photoBubbleSize(bitmap) // задача 77: по пропорциям снимка
                    .clip(RoundedCornerShape(8.dp))
                    .combinedClickable(
                        onClick = { if (onPreviewClick != null) onPreviewClick.invoke() else showFull = true },
                        onLongClick = onLongPress,
                    ),
            )
            Spacer(Modifier.height(6.dp))
        }
        // Имя и размер нужны, только пока картинки ещё нет (идёт приём).
        // Картинка на месте - она и есть сообщение (решение владельца).
        val hasPreview = bitmap != null ||
            ((GroupFileMarker.isAnimatedImage(info) || GroupFileMarker.isSticker(info)) &&
                previewPath != null)
        if (!hasPreview) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(fileIconFor(info.mediaType), contentDescription = null, modifier = Modifier.size(28.dp), tint = fileTextColor)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    info.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = fileTextColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(GroupFileMarker.formatSize(info.sizeBytes), style = MaterialTheme.typography.labelSmall, color = fileTextColor.copy(alpha = 0.7f))
            }
            // Кнопка «Скачать»: пока файл не просили и он не идёт.
            if (!isFromMe && transfer == null && !state.pending) {
                IconButton(onClick = state.onDownload, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Download, contentDescription = stringResource(R.string.gf_download_cd), tint = ApuBubbleAccentColor)
                }
            }
        }
        val statusKind = when {
            isFromMe -> if (state.seeded > 0) GfStatus.SEEDED else GfStatus.WAIT_REQUESTS
            complete -> GfStatus.DONE
            state.stalled -> GfStatus.STALLED
            transfer != null -> when (transfer.state) {
                "FAILED" -> GfStatus.FAILED
                "OFFERED", "TRANSFERRING", "VERIFYING" -> GfStatus.RECEIVING
                else -> GfStatus.WAITING
            }
            state.pending -> GfStatus.PENDING
            else -> GfStatus.NONE
        }
        val status = when (statusKind) {
            GfStatus.SEEDED -> stringResource(R.string.gf_status_seeded, state.seeded)
            GfStatus.WAIT_REQUESTS -> stringResource(R.string.gf_status_wait_requests)
            GfStatus.DONE -> stringResource(R.string.gf_status_done)
            GfStatus.STALLED -> stringResource(R.string.gf_status_stalled, transfer?.completedChunks ?: 0, transfer?.chunkCount ?: 0)
            GfStatus.FAILED -> stringResource(R.string.gf_status_failed)
            GfStatus.RECEIVING -> stringResource(R.string.gf_status_receiving, transfer?.completedChunks ?: 0, transfer?.chunkCount ?: 0)
            GfStatus.WAITING -> stringResource(R.string.gf_status_waiting)
            GfStatus.PENDING -> stringResource(R.string.gf_status_pending)
            GfStatus.NONE -> ""
        }
        // С картинкой на месте служебные строки не нужны: «Получено ✓»
        // очевидно, остальное покажем, только пока что-то идёт не так.
        val statusVisible = when {
            !hasPreview -> statusKind != GfStatus.NONE
            isFromMe -> statusKind == GfStatus.SEEDED
            else -> statusKind in setOf(GfStatus.RECEIVING, GfStatus.WAITING, GfStatus.PENDING, GfStatus.FAILED, GfStatus.STALLED)
        }
        if (statusVisible) {
            Text(status, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp), color = fileTextColor.copy(alpha = 0.75f))
        }
        if (transfer != null && !complete && transfer.chunkCount > 0 && transfer.state != "FAILED") {
            ApuPremiumLinearProgress(
                fraction = transfer.completedChunks.toFloat() / transfer.chunkCount.toFloat(),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (transfer != null && (transfer.state == "FAILED" || state.stalled) && !isFromMe) {
            ApuTextAction(
                label = if (state.stalled) stringResource(R.string.gf_ask_other) else stringResource(R.string.gf_download_again),
                onClick = state.onDownload,
            )
        }
    }
        // Раунд 168: «три точки» в правом верхнем углу карточки; тап -
        // три горизонтальных пузыря в гамме APU (как в «Избранном»).
        val cardHasPreview = previewBitmap != null ||
            ((GroupFileMarker.isAnimatedImage(info) || GroupFileMarker.isSticker(info)) &&
                previewPath != null)
        val hasActions = state.onSave != null || state.onShare != null ||
            state.onFavorite != null || messageActions.isNotEmpty()
        // Без картинки точки не накрывают кнопку «Скачать»: меню файла
        // показываем, когда копия уже на телефоне, либо как раньше у превью.
        if (hasActions && (cardHasPreview || state.onSave != null || state.onShare != null)) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(32.dp)
                    .apuBubbleSurface(shape = CircleShape)
                    .clickable { showActions = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.sv_actions),
                    tint = ApuBubbleAccentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(
                expanded = showActions,
                onDismissRequest = { showActions = false },
            ) {
                Column(
                    modifier = Modifier
                        .padding(8.dp)
                        .widthIn(min = 210.dp, max = 320.dp),
                ) {
                    val save = state.onSave
                    if (prependFileActions && save != null) {
                        ApuActionBubble(stringResource(R.string.ft_save_folder), Icons.Filled.Save) {
                            showActions = false
                            save()
                        }
                    }
                    val share = state.onShare
                    if (prependFileActions && share != null) {
                        ApuActionBubble(stringResource(R.string.admin_share), Icons.Filled.Share) {
                            showActions = false
                            share()
                        }
                    }
                    val favorite = state.onFavorite
                    if (prependFileActions && favorite != null) {
                        // Раунд 211: у карточки в сообществе теперь и действия
                        // сообщения; файловое различаем подписью, как в личке.
                        ApuActionBubble(stringResource(R.string.chat_file_to_saved), Icons.Filled.Star) {
                            showActions = false
                            favorite()
                        }
                    }
                    // Раунд 211: за файловыми - весь функционал сообщения
                    // (владелец: меню точек должно быть полным).
                    messageActions.forEach { action ->
                        ApuActionBubble(
                            label = action.title,
                            icon = action.icon,
                            destructive = action.destructive,
                        ) {
                            showActions = false
                            action.onClick()
                        }
                    }
                }
            }
        }
    }
}

/** Значок по типу файла: картинка, видео, звук, PDF, прочее. */
fun fileIconFor(mediaType: String): ImageVector = when {
    mediaType.startsWith("image/") -> Icons.Filled.ImageIcon
    mediaType.startsWith("video/") -> Icons.Filled.Movie
    mediaType.startsWith("audio/") -> Icons.Filled.MusicNote
    mediaType == "application/pdf" -> Icons.Filled.Description
    else -> Icons.Filled.InsertDriveFile
}

/** Состояние строки статуса файла группы. Логика работает с кодами, а не с текстом (текст зависит от языка). */
private enum class GfStatus { SEEDED, WAIT_REQUESTS, DONE, STALLED, FAILED, RECEIVING, WAITING, PENDING, NONE }
