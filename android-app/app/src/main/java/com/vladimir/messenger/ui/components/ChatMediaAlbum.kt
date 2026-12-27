package com.vladimir.messenger.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import java.io.File

/** Один кадр альбома: передача, её превью и сообщение, которому кадр принадлежит. */
data class ChatAlbumMediaItem(
    val transfer: FileTransferEntity,
    val previewFile: File?,
    val messageId: String,
)

/**
 * Пузырь-альбом личного чата (п. T 2026-12-27): пачка картинок одной сеткой,
 * как в Telegram. Тап по кадру открывает общий просмотрщик с листанием по
 * всему альбому, долгое нажатие — меню сообщения этого кадра (выбор/реакции),
 * как у одиночных пузырей. Видео в альбомы пока не складываются: у них нет
 * статичного превью в ленте, карточка файла честнее.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatMediaAlbumBubble(
    items: List<ChatAlbumMediaItem>,
    isFromMe: Boolean,
    selectionMode: Boolean,
    onToggleItem: (String) -> Unit,
    onSwipeReplyItem: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (items.size < 2) return
    val shown = items.take(MAX_ALBUM_CELLS)
    val extra = items.size - shown.size
    // Ключ — список id сообщений: equals-сравнение ключей remember переживёт
    // пересоздание списка items на каждой рекомпозиции экрана.
    val albumKey = items.map { it.messageId }
    var viewerIndex by remember(albumKey) { mutableStateOf<Int?>(null) }
    val openable = remember(albumKey) { items.indices.filter { items[it].previewFile != null } }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .swipeToReply(enabled = onSwipeReplyItem != null) {
                onSwipeReplyItem?.invoke(items.first().messageId)
            },
        horizontalArrangement = if (isFromMe) Arrangement.End else Arrangement.Start,
    ) {
        Box(
            Modifier.widthIn(max = 300.dp)
                .clip(RoundedCornerShape(18.dp)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                albumRows(shown.size).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        row.forEach { position ->
                            val item = shown[position]
                            val isLastShown = position == shown.lastIndex && extra > 0
                            Box(
                                Modifier.weight(1f)
                                    .aspectRatio(if (row.size == 1 && shown.size == 3) 2f else 1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .combinedClickable(
                                        onClick = {
                                            if (selectionMode) {
                                                onToggleItem(item.messageId)
                                            } else {
                                                val at = openable.indexOf(position)
                                                if (at >= 0) viewerIndex = at
                                            }
                                        },
                                        onLongClick = { onToggleItem(item.messageId) },
                                    ),
                            ) {
                                AlbumCellImage(item.previewFile)
                                if (isLastShown) {
                                    Box(
                                        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            "+$extra",
                                            color = Color.White,
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val at = viewerIndex
    if (at != null && openable.isNotEmpty()) {
        PhotoViewer(
            photos = openable.map { PhotoSource.File(items[it].previewFile!!.absolutePath) },
            initialIndex = at.coerceIn(0, openable.lastIndex),
            onDismiss = { viewerIndex = null },
        )
    }
}

private const val MAX_ALBUM_CELLS = 9

/** Раскладка сетки по-telegramp: 3 — широкий верх + два низа, хвосты не образуют одинокую ячейку. */
private fun albumRows(count: Int): List<List<Int>> = when (count) {
    2 -> listOf(listOf(0, 1))
    3 -> listOf(listOf(0), listOf(1, 2))
    4 -> listOf(listOf(0, 1), listOf(2, 3))
    else -> {
        val rows = (0 until count).chunked(3).map { it.toMutableList() }.toMutableList()
        if (rows.size > 1 && rows.last().size == 1) {
            val moved = rows[rows.lastIndex - 1].removeAt(rows[rows.lastIndex - 1].lastIndex)
            rows[rows.lastIndex] = mutableListOf(moved, rows.last().single())
        }
        rows
    }
}

/** Миниатюра кадра тем же путём, что одиночный пузырь (`AvatarBitmaps`), но без полной карточки. */
@Composable
private fun AlbumCellImage(previewFile: File?) {
    val path = previewFile?.absolutePath
    var bitmap by remember(path) {
        mutableStateOf(AvatarBitmaps.cachedFile(path, sampleSize = 2))
    }
    LaunchedEffect(path) {
        if (bitmap == null && path != null) bitmap = AvatarBitmaps.loadFile(path, sampleSize = 2)
    }
    val shown = bitmap
    if (shown != null) {
        Image(
            bitmap = shown.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
