package com.vladimir.messenger.ui.components

import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.remember
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star

import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.data.file.FileTransferRouter
import com.vladimir.messenger.data.local.entity.FileTransferEntity

/** Chat bubble for a direct file transfer with honest state and progress. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileTransferBubble(
    transfer: FileTransferEntity,
    isFromMe: Boolean,
    messageStatus: com.vladimir.messenger.domain.model.MessageStatus? = null,
    modifier: Modifier = Modifier,
    onSaveClick: (() -> Unit)? = null,
    /** Раунд 43: файл превью картинки - показываем фото прямо в пузыре. */
    previewFile: java.io.File? = null,
    /** Раунд 44: «Поделиться» из меню картинки. */
    onShareClick: (() -> Unit)? = null,
    /** Переслать файл себе в «Избранное». Доступно для принятых файлов. */
    onSaveToFavorites: (() -> Unit)? = null,
    /**
     * Раунд 120: долгое нажатие на картинке/гифке открывает меню СООБЩЕНИЯ
     * (реакции, «В избранное»), как у текстовых пузырей. Раньше жест
     * открывал только меню файла (сохранить/поделиться) и только у принятых
     * картинок, поэтому реакцию на гифке поставить не мог никто.
     */
    onLongPress: (() -> Unit)? = null,
    /** «Поставить реакцию» в меню голосового сообщения. */
    onReactClick: (() -> Unit)? = null,
    onSwipeReply: (() -> Unit)? = null,
    /** Explicitly restart a non-delivered outgoing transfer from the system picker. */
    onRetry: (() -> Unit)? = null,
    /**
     * Задача 83: подпись с нашей короткой ссылкой - тап по фото ведёт к
     * источнику в APU (код приходит из подписи в имени файла).
     */
    onOpenPhotoSource: ((String) -> Unit)? = null,
) {
    val messenger = com.vladimir.messenger.ui.theme.LocalMessengerColors.current
    val background = if (isFromMe) messenger.messageBubbleOwn else messenger.messageBubbleOther
    val bubbleTextColor = if (isFromMe) messenger.messageBubbleOwnText else messenger.messageBubbleOtherText
    // Кружок — обычный зашифрованный MP4 с устойчивой меткой в имени.
    val isVideoNote = remember(transfer.displayName) { com.vladimir.messenger.util.VideoNote.isVideoNote(transfer.displayName) }
    // Фото из чата: подпись едет в имени файла (PhotoCaption), показываем её
    // под снимком, а само имя — по-человечески, без служебного хвоста.
    val photoCaption = remember(transfer.displayName) { com.vladimir.messenger.util.PhotoCaption.parse(transfer.displayName) }
    val shownName = remember(transfer.displayName) { com.vladimir.messenger.util.PhotoCaption.prettyName(transfer.displayName) }
    if (isVideoNote && previewFile != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .swipeToReply(enabled = onSwipeReply != null) { onSwipeReply?.invoke() },
            contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            VideoNoteBubble(file = previewFile, onLongPress = onLongPress)
        }
        return
    }
    // Голосовое (имя файла несёт волну): проигрыватель и меню, когда локальная копия есть.
    val voiceInfo = remember(transfer.displayName) { com.vladimir.messenger.util.VoiceNote.parse(transfer.displayName) }
    if (voiceInfo != null && previewFile != null) {
        val voiceActions = buildList<ApuAction> {
            onSaveClick?.let { save -> add(ApuAction(stringResource(R.string.ft_save_folder), Icons.Filled.Save) { save() }) }
            onShareClick?.let { share -> add(ApuAction(stringResource(R.string.admin_share), Icons.Filled.Share) { share() }) }
            onSaveToFavorites?.let { fav -> add(ApuAction(stringResource(R.string.chat_file_to_saved), Icons.Filled.Star) { fav() }) }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                // Свайп по всей строке голосового - тот же ответ, что у текстовых пузырей.
                .swipeToReply(enabled = onSwipeReply != null) { onSwipeReply?.invoke() },
            contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .apuBubbleSurface(color = background, shape = RoundedCornerShape(18.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                VoiceActionsRow(
                    file = previewFile,
                    info = voiceInfo,
                    textColor = bubbleTextColor,
                    actions = voiceActions,
                    onLongPress = onLongPress,
                    onReact = onReactClick,
                )
            }
        }
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .swipeToReply(enabled = onSwipeReply != null) { onSwipeReply?.invoke() },
        horizontalArrangement = if (isFromMe) Arrangement.End else Arrangement.Start,
    ) {
        // Раунд 169/170: стикер (webp и видео-webm) парит в чате - без
        // подложки пузыря; остаётся только анимированная картинка.
        val stickerFloat = previewFile != null && (
            transfer.displayName.startsWith(com.vladimir.messenger.data.file.STICKER_FILE_PREFIX, ignoreCase = true) ||
                transfer.displayName.lowercase().endsWith(".webp") ||
                transfer.displayName.lowercase().endsWith(".webm")
            )
        val contentColor = if (stickerFloat) MaterialTheme.colorScheme.onBackground else bubbleTextColor
        Column(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .then(
                    if (stickerFloat) Modifier
                    else Modifier.apuBubbleSurface(color = background)
                )
                .padding(if (stickerFloat) 0.dp else 12.dp),
        ) {
            // Превью картинки: исходящее доступно сразу, входящее - после
            // приёма (COMPLETE).
            // Чтение файла - в фоне: на главном потоке каждое превью
            // задерживало отрисовку переписки.
            val previewPath = previewFile?.absolutePath
            var previewBitmap by androidx.compose.runtime.remember(previewPath) {
                androidx.compose.runtime.mutableStateOf(
                    AvatarBitmaps.cachedFile(previewPath, sampleSize = 2)
                )
            }
            androidx.compose.runtime.LaunchedEffect(previewPath) {
                if (previewBitmap == null && previewPath != null) {
                    previewBitmap = AvatarBitmaps.loadFile(previewPath, sampleSize = 2)
                }
            }
            // Раунд 170: стикер - и webp, и видео-webm (генераторы стикеров).
            val isSticker = transfer.displayName.startsWith(com.vladimir.messenger.data.file.STICKER_FILE_PREFIX, ignoreCase = true) ||
                transfer.displayName.lowercase().endsWith(".webp") ||
                transfer.displayName.lowercase().endsWith(".webm")
            val isImage = transfer.mediaType.startsWith("image/") || isSticker
            val isGif = transfer.mediaType.equals("image/gif", ignoreCase = true) ||
                transfer.displayName.lowercase().endsWith(".gif")
            // Раунд 166: анимированный webp крутится как гифка; webm -
            // покадрово. Всю анимацию рисует StickerAnimated.
            val isAnimated = isGif ||
                transfer.mediaType.equals("image/webp", ignoreCase = true) ||
                transfer.displayName.lowercase().endsWith(".webp") ||
                isSticker
            // Раунд 172: стикеру меню нужно и без битмапа (у webm его не
            // бывает): удалить/поделиться/в избранное - по точкам и удержанию.
            val canActOnImage = isImage && (previewBitmap != null || isSticker) &&
                (transfer.direction == "OUTGOING" || transfer.state == "COMPLETE")
            var imageMenuOpen = androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(false)
            }
            // Локальная копия ради умного приведения к non-null: у делегата
            // (var ... by) его не бывает.
            val shownPreview = previewBitmap
            // Нажатие - фото на весь экран (щипок увеличивает).
            var showFullImage by androidx.compose.runtime.remember(previewPath) {
                androidx.compose.runtime.mutableStateOf(false)
            }
            // Задача 83: наша короткая ссылка в подписи - ведём к источнику.
            val sourceCode = androidx.compose.runtime.remember(photoCaption) {
                com.vladimir.messenger.data.link.ShortLinks.codeOf(photoCaption)
            }
            val photoClick: () -> Unit = {
                if (sourceCode != null && onOpenPhotoSource != null) onOpenPhotoSource.invoke(sourceCode)
                else showFullImage = true
            }
            // Раунд 172: стикер увеличивается БЕЗ остановки анимации
            // (StickerViewer), обычные фото - через PhotoViewer.
            if (showFullImage && previewPath != null) {
                if (isSticker) {
                    com.vladimir.messenger.ui.components.StickerViewer(
                        file = java.io.File(previewPath),
                        onDismiss = { showFullImage = false },
                    )
                } else if (!com.vladimir.messenger.data.sticker.StickerLibrary
                    .isWebmFile(java.io.File(previewPath))
                ) {
                    PhotoViewer(
                        photos = listOf(PhotoSource.File(previewPath)),
                        onDismiss = { showFullImage = false },
                    )
                }
            }
            if (shownPreview == null && isSticker && previewPath != null) {
                // Раунд 172: у webm-стикера статичного кадра нет (и не нужно) -
                // рисуем анимацию сразу; раньше пузырь оставался без картинки.
                com.vladimir.messenger.ui.components.StickerAnimated(
                    file = java.io.File(previewPath),
                    contentDescription = transfer.displayName,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(maxWidth = 340.dp, maxHeight = 360.dp)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .combinedClickable(
                            onClick = photoClick,
                            onLongClick = {
                                val messageMenu = onLongPress
                                if (messageMenu != null) messageMenu()
                                else if (canActOnImage) imageMenuOpen.value = true
                            },
                        ),
                )
            } else if (shownPreview != null && isImage) {
                // Раунд 44: картинка показывается полноценно, без имени файла и
                // размера. Действия (сохранить/поделиться) - в меню: три точки в
                // правом верхнем углу или удержание пальца.
                // Пропорции - как у самой фотографии: широкая занимает ширину
                // пузыря (до 340 dp), высокая - до 320 dp в высоту и уже по
                // ширине. Раньше любая картинка вписывалась в ширину и
                // обрезалась по высоте (Crop), и портретный снимок терял верх
                // и низ - как в квадратном превью у отправителя.
                val ratio = shownPreview.width.toFloat() / shownPreview.height.coerceAtLeast(1).toFloat()
                Box {
                    if (isAnimated) {
                        // Раунд 170: гифки/webp крутит Coil, webm-стикеры -
                        // покадрово (StickerAnimated). Рамку берём у файла.
                        com.vladimir.messenger.ui.components.StickerAnimated(
                            file = java.io.File(previewPath),
                            contentDescription = transfer.displayName,
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (stickerFloat) Modifier else Modifier.edgeToEdgeInBubble(12.dp))
                                .sizeIn(maxWidth = 340.dp, maxHeight = 320.dp)
                                .aspectRatio(ratio.coerceIn(0.4f, 3f))
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = photoClick,
                                    onLongClick = {
                                        val messageMenu = onLongPress
                                        if (messageMenu != null) messageMenu()
                                        else if (canActOnImage) imageMenuOpen.value = true
                                    },
                                ),
                        )
                    } else {
                    androidx.compose.foundation.Image(
                        bitmap = shownPreview.asImageBitmap(),
                        contentDescription = transfer.displayName,
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (stickerFloat) Modifier else Modifier.edgeToEdgeInBubble(12.dp))
                            .sizeIn(maxWidth = 340.dp, maxHeight = if (stickerFloat) 360.dp else 320.dp)
                            .aspectRatio(ratio.coerceIn(0.4f, 3f))
                            .clip(RoundedCornerShape(12.dp))
                            .combinedClickable(
                                onClick = photoClick,
                                onLongClick = {
                                    val messageMenu = onLongPress
                                    if (messageMenu != null) messageMenu()
                                    else if (canActOnImage) imageMenuOpen.value = true
                                },
                            ),
                    )
                    }
                    if (canActOnImage) {
                        Box(
                            modifier = Modifier
                                .align(androidx.compose.ui.Alignment.TopEnd)
                                .padding(6.dp)
                                .size(30.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.ft_image_actions),
                                tint = Color.White,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .clickable {
                                        // Раунд 209: «три точки» открывают ТО ЖЕ
                                        // меню сообщения, что и удержание пальца
                                        // (владелец: меню должно быть одно, как на
                                        // его скрине «Действия с сообщением»).
                                        // Прежний короткий список файла остаётся
                                        // только там, где сообщения ещё нет.
                                        val messageMenu = onLongPress
                                        if (messageMenu != null) messageMenu()
                                        else imageMenuOpen.value = true
                                    }
                                    .padding(6.dp),
                            )
                        }
                        androidx.compose.material3.DropdownMenu(
                            expanded = imageMenuOpen.value,
                            onDismissRequest = { imageMenuOpen.value = false },
                        ) {
                            if (onSaveClick != null) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ft_save_folder)) },
                                    onClick = {
                                        imageMenuOpen.value = false
                                        onSaveClick()
                                    },
                                )
                            }
                            if (onShareClick != null) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.admin_share)) },
                                    onClick = {
                                        imageMenuOpen.value = false
                                        onShareClick()
                                    },
                                )
                            }
                            if (onSaveToFavorites != null) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_to_saved)) },
                                    onClick = {
                                        imageMenuOpen.value = false
                                        onSaveToFavorites()
                                    },
                                )
                            }
                        }
                    }
                }
                if (photoCaption != null) {
                    Text(
                        photoCaption,
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(modifier = Modifier.padding(2.dp))
            }
            if (!(stickerFloat && isSticker)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = iconFor(transfer.mediaType),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        shownName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        FileTransferRouter.formatSize(transfer.totalBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            }
            Spacer(modifier = Modifier.padding(2.dp))
            // У парящего стикера служебной строки нет: «Получено ✓» -
            // лишний текст под картинкой (раунд 169).
            if (!(stickerFloat && transfer.state == "COMPLETE")) {
                Text(
                    stateLabel(transfer, messageStatus),
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.9f),
                )
            }
            if (transfer.state == "TRANSFERRING" && transfer.transferredBytes > 0) {
                val now = System.currentTimeMillis()
                val stalled = now - transfer.updatedAtMs > 45_000L
                if (!stalled) {
                    val elapsedMs = now - transfer.createdAtMs
                    if (elapsedMs > 1000) {
                        val bytesPerSec = (
                            transfer.transferredBytes.toDouble() * 1_000.0 / elapsedMs.toDouble()
                        ).coerceAtMost(Long.MAX_VALUE.toDouble()).toLong()
                        if (bytesPerSec > 0) {
                            val remaining = transfer.totalBytes - transfer.transferredBytes
                            val etaSec = remaining / bytesPerSec
                            Text(
                                stringResource(R.string.transfer_speed_eta_tpl, formatSpeed(androidx.compose.ui.platform.LocalContext.current, bytesPerSec), formatEta(androidx.compose.ui.platform.LocalContext.current, etaSec)),
                                style = MaterialTheme.typography.labelSmall,
                                color = contentColor.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
            }
            val progress = transferProgress(transfer)
            if (progress != null && transfer.state != "COMPLETE" && transfer.state != "FAILED") {
                ApuPremiumLinearProgress(
                    fraction = progress,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (!(previewBitmap != null && isImage) && onSaveClick != null) {
                ApuTextAction(label = stringResource(R.string.ft_save_folder), onClick = onSaveClick)
            }
            // У документов и видео превью нет, меню картинки тоже - поэтому
            // «В избранное» выносим отдельной кнопкой.
            if (!(previewBitmap != null && isImage) && onSaveToFavorites != null) {
                ApuTextAction(label = stringResource(R.string.chat_to_saved), onClick = onSaveToFavorites)
            }
            if (isFromMe && onRetry != null) {
                ApuTextAction(label = stringResource(R.string.ft_retry), onClick = onRetry)
            }
        }
    }
}

private fun iconFor(mediaType: String): ImageVector = when {
    mediaType.startsWith("image/") -> Icons.Default.Image
    mediaType.startsWith("video/") -> Icons.Default.Movie
    mediaType.startsWith("audio/") -> Icons.Default.MusicNote
    mediaType == "application/pdf" -> Icons.Default.Description
    else -> Icons.Default.InsertDriveFile
}

@Composable
private fun stateLabel(
    transfer: FileTransferEntity,
    messageStatus: com.vladimir.messenger.domain.model.MessageStatus?,
): String {
    if (transfer.direction == "OUTGOING" &&
        messageStatus == com.vladimir.messenger.domain.model.MessageStatus.FILE_EXPIRED
    ) {
        return stringResource(R.string.fsl_expired_storage)
    }
    val ofChunks = if (transfer.chunkCount > 0) {
        " ${transfer.completedChunks}/${transfer.chunkCount}"
    } else {
        ""
    }
    // Приём стоит: место под пересылку кончилось. Передача не провалена -
    // отправитель повторит, как только владелец подвинет ползунок или
    // очистит завершённые.
    if (transfer.state != "FAILED" && transfer.errorCode == "NO_SPACE") {
        return stringResource(R.string.fsl_no_space, ofChunks)
    }
    return when (transfer.state) {
        "PREPARING" -> stringResource(R.string.fsl_preparing)
        "PREPARED" -> stringResource(R.string.fsl_queued)
        "OFFERED" -> stringResource(R.string.fsl_incoming)
        "TRANSFERRING" -> if (transfer.direction == "OUTGOING") {
            stringResource(R.string.fsl_sending, ofChunks)
        } else if (System.currentTimeMillis() - transfer.updatedAtMs > 45_000L) {
            stringResource(R.string.fsl_stalled, ofChunks)
        } else if (transfer.custodianNodeId.isNotBlank()) {
            stringResource(R.string.fsl_recv_custodian, ofChunks)
        } else {
            stringResource(R.string.fsl_recv, ofChunks)
        }
        "VERIFYING" -> stringResource(R.string.fsl_verifying)
        "SENT" -> stringResource(R.string.fsl_sent_wait)
        "COMPLETE" -> if (transfer.direction == "OUTGOING") stringResource(R.string.fsl_delivered) else stringResource(R.string.fsl_saved)
        "FAILED" -> stringResource(R.string.fsl_error, transfer.errorCode ?: stringResource(R.string.fsl_unknown))
        "EXPIRED" -> stringResource(R.string.fsl_expired)
        "CANCELLED" -> stringResource(R.string.fsl_cancelled)
        "WAITING_RECIPIENT" -> if (transfer.custodianNodeId.isNotBlank()) {
            stringResource(R.string.fsl_keeper_wait)
        } else {
            stringResource(R.string.fsl_wait_online)
        }
        // Файл лежит у третьего телефона (этап 7 роя): получатель заберёт
        // его, даже если отправитель выйдет из сети.
        "CUSTODIED" -> {
            val holders = transfer.custodianNodeId.split(',').count { it.isNotBlank() }
            if (holders > 1) {
                stringResource(R.string.fsl_custody_many, holders)
            } else {
                stringResource(R.string.fsl_custody_one)
            }
        }
        else -> transfer.state
    }
}

private fun formatSpeed(context: android.content.Context, bytesPerSec: Long): String = when {
    bytesPerSec >= 1024 * 1024 -> context.getString(R.string.speed_mb_s, bytesPerSec / (1024.0 * 1024.0))
    bytesPerSec >= 1024 -> context.getString(R.string.speed_kb_s, bytesPerSec / 1024.0)
    else -> context.getString(R.string.speed_b_s, bytesPerSec)
}

private fun formatEta(context: android.content.Context, seconds: Long): String = when {
    seconds >= 3600 -> context.getString(R.string.eta_h_m, seconds / 3600, seconds % 3600 / 60)
    seconds >= 60 -> context.getString(R.string.eta_m_s, seconds / 60, seconds % 60)
    else -> context.getString(R.string.eta_s, seconds)
}

private fun transferProgress(transfer: FileTransferEntity): Float? = when {
    transfer.chunkCount <= 0 -> null
    transfer.state == "COMPLETE" -> 1f
    transfer.totalBytes <= 0 -> null
    else -> (transfer.transferredBytes.toFloat() / transfer.totalBytes.toFloat())
        .coerceIn(0f, 1f)
}
