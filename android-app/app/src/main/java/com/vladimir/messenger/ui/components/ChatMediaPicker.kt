package com.vladimir.messenger.ui.components

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vladimir.messenger.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Один выбранный в галерее элемент: картинка или видео. */
data class ChatMediaPick(val uri: Uri, val isVideo: Boolean)

private data class MediaRow(val uri: Uri, val isVideo: Boolean, val durationMs: Long)

private fun mediaPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

private fun hasMediaPermissions(context: Context): Boolean =
    mediaPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

/** Последние фото и видео устройства, новые первыми. Вызывать не с главного потока. */
private fun loadRecentMedia(context: Context, limit: Int = 300): List<MediaRow> {
    val base = MediaStore.Files.getContentUri("external")
    val projection = arrayOf(
        MediaStore.Files.FileColumns._ID,
        MediaStore.Files.FileColumns.MEDIA_TYPE,
        MediaStore.Files.FileColumns.DURATION,
        MediaStore.Files.FileColumns.DATE_ADDED,
    )
    val selection =
        "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?,?)"
    val selectionArgs = arrayOf(
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
    )
    val cursor = if (Build.VERSION.SDK_INT >= 30) {
        val queryArgs = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
            putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.Files.FileColumns.DATE_ADDED),
            )
            putInt(
                ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_ARG_SORT_DIRECTION_DESCENDING,
            )
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        context.contentResolver.query(base, projection, queryArgs, null)
    } else {
        @Suppress("DEPRECATION")
        context.contentResolver.query(
            base, projection, selection, selectionArgs,
            "${MediaStore.Files.FileColumns.DATE_ADDED} DESC LIMIT $limit",
        )
    }
    val rows = mutableListOf<MediaRow>()
    cursor?.use {
        val idColumn = it.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
        val typeColumn = it.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
        val durationColumn = it.getColumnIndex(MediaStore.Files.FileColumns.DURATION)
        while (it.moveToNext()) {
            val id = it.getLong(idColumn)
            val isVideo = it.getInt(typeColumn) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            val duration = if (durationColumn >= 0 && !it.isNull(durationColumn)) it.getLong(durationColumn) else 0L
            rows += MediaRow(ContentUris.withAppendedId(base, id), isVideo, duration)
        }
    }
    return rows
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).toInt()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes > 0) "$minutes:${seconds.toString().padStart(2, '0')}" else seconds.toString()
}

/**
 * Выбор фото и видео из галереи в телеграм-стиле (просьба владельца
 * 2026-12-27: «чтобы выбиралось как в телеграм»): большая плитка камеры
 * в первой колонке, кружки выбора с порядковым номером, отправка пачкой
 * одной кнопкой. В одиночном режиме тап сразу подтверждает выбор —
 * так галереи пользуются каналы и группы (их отправка пока по одному).
 *
 * Без разрешения на медиа показывает объяснение и запасной путь через
 * системный выбор файла ([onFile]).
 */
@Composable
fun ChatMediaPickerSheet(
    multiSelect: Boolean,
    onDismiss: () -> Unit,
    onCamera: () -> Unit,
    onFile: () -> Unit,
    onPicked: (List<ChatMediaPick>) -> Unit,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasMediaPermissions(context)) }
    var media by remember { mutableStateOf<List<MediaRow>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<List<MediaRow>>(emptyList()) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        granted = result.values.all { it } && hasMediaPermissions(context)
    }
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        loading = true
        media = withContext(Dispatchers.IO) {
            runCatching { loadRecentMedia(context) }.getOrDefault(emptyList())
        }
        loading = false
    }

    fun toggle(row: MediaRow) {
        if (multiSelect) {
            selected = if (row in selected) selected - row else selected + row
        } else {
            onPicked(listOf(ChatMediaPick(row.uri, row.isVideo)))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f),
            ) {
                Column(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.fillMaxWidth().padding(top = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(width = 44.dp, height = 4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color(0xFFC9CED6)),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close))
                        }
                        Text(
                            stringResource(R.string.chat_media_picker_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected.isNotEmpty()) {
                            Text(
                                selected.size.toString(),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(end = 16.dp),
                            )
                        }
                    }
                    when {
                        !granted -> MediaPermissionContent(
                            onAllow = { permissionLauncher.launch(mediaPermissions()) },
                            onFile = onFile,
                        )
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        media.isEmpty() -> Box(
                            Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.chat_media_picker_empty),
                                textAlign = TextAlign.Center,
                            )
                        }
                        else -> LazyVerticalStaggeredGrid(
                            columns = StaggeredGridCells.Fixed(3),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalItemSpacing = 2.dp,
                        ) {
                            item {
                                // Камера — высокая плитка первой колонки, как в Telegram:
                                // staggered-сетка обтекает её остальными кадрами.
                                Box(
                                    Modifier.aspectRatio(0.5f)
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color(0xFF3A4150), Color(0xFF232833)),
                                            ),
                                        )
                                        .apuTapHaptics()
                                        .clickable { onCamera() },
                                ) {
                                    Icon(
                                        Icons.Filled.PhotoCamera,
                                        contentDescription = stringResource(R.string.chat_photo_take),
                                        tint = Color.White.copy(alpha = 0.9f),
                                        modifier = Modifier.align(Alignment.Center).size(36.dp),
                                    )
                                }
                            }
                            items(media, key = { it.uri.toString() }) { row ->
                                MediaCell(
                                    row = row,
                                    order = if (multiSelect) selected.indexOf(row).let { if (it >= 0) it + 1 else 0 } else 0,
                                    showBadge = multiSelect,
                                    onClick = { toggle(row) },
                                )
                            }
                        }
                    }
                    if (multiSelect && selected.isNotEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().padding(12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Button(
                                onClick = {
                                    onPicked(selected.map { ChatMediaPick(it.uri, it.isVideo) })
                                },
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                ),
                            ) {
                                Icon(Icons.Filled.ArrowUpward, contentDescription = null)
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.action_send))
                                Spacer(Modifier.size(6.dp))
                                Text(selected.size.toString(), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaPermissionContent(onAllow: () -> Unit, onFile: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Filled.Image,
            contentDescription = null,
            tint = Color(0xFF9AA3AF),
            modifier = Modifier.size(52.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.chat_media_picker_allow_hint),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onAllow) {
            Text(stringResource(R.string.chat_media_picker_allow))
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onFile) {
            Text(stringResource(R.string.chat_media_picker_system))
        }
    }
}

@Composable
private fun MediaCell(row: MediaRow, order: Int, showBadge: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    Box(
        Modifier.aspectRatio(1f)
            .clip(RoundedCornerShape(2.dp))
            .apuTapHaptics()
            .clickable { onClick() },
    ) {
        AsyncImage(
            model = remember(row.uri) {
                ImageRequest.Builder(context)
                    .data(row.uri)
                    .size(360)
                    .crossfade(false)
                    .build()
            },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (row.isVideo) {
            Row(
                Modifier.align(Alignment.BottomStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    formatDuration(row.durationMs),
                    color = Color.White,
                    fontSize = 11.sp,
                )
            }
        }
        if (showBadge) {
            // Кружок выбора: пустой у невыбранного; залитый с порядковым номером — у выбранного.
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .then(
                        if (order > 0) {
                            Modifier.background(MaterialTheme.colorScheme.primary)
                        } else {
                            Modifier.background(Color.Black.copy(alpha = 0.25f))
                                .border(2.dp, Color.White, CircleShape)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (order > 0) {
                    Text(
                        order.toString(),
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
