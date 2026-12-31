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
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vladimir.messenger.R
import com.vladimir.messenger.data.diagnostics.DiagnosticsReport
import com.vladimir.messenger.data.video.VideoQuality
import com.vladimir.messenger.data.video.VideoTranscoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Один выбранный в галерее элемент: картинка или видео. Для видео несёт
 * выбранное качество перекодирования ([videoQuality]): пикер показывает
 * выбор, когда выбрано хоть одно видео, а пережимает уже хост вложений.
 */
data class ChatMediaPick(
    val uri: Uri,
    val isVideo: Boolean,
    val videoQuality: VideoQuality = VideoQuality.ORIGINAL,
)

private data class MediaRow(
    val uri: Uri,
    val isVideo: Boolean,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long = 0L,
)

private fun mediaPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 34) {
        // «Выбранные фото» (Android 14): без этого литерала система не предложит
        // частичный доступ, а запрос двух полных разрешений вернёт отказ.
        arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        )
    } else if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

private fun hasMediaPermissions(context: Context): Boolean {
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    if (Build.VERSION.SDK_INT >= 33) {
        // Полный доступ или частичный («выбранные фото»): галерея в обоих
        // случаях отдаёт то, что доступно, пустого тупика быть не должно.
        return (granted(Manifest.permission.READ_MEDIA_IMAGES) &&
            granted(Manifest.permission.READ_MEDIA_VIDEO)) ||
            (Build.VERSION.SDK_INT >= 34 &&
                granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED"))
    }
    return granted(Manifest.permission.READ_EXTERNAL_STORAGE)
}

/**
 * Последние фото и видео устройства, новые первыми. Вызывать не с главного потока.
 *
 * Задача 37 (жалоба владельца на CUBOT/Android 14): прежний единый запрос
 * к `Files.getContentUri("external")` через Bundle-аргументы на ряде
 * прошивок молча возвращал пусто. Теперь — типизированные коллекции
 * Images/Video классическим запросом, сначала основной том, при пустом
 * результате — внешний; сбои пишутся в лог, а не глотаются в «пусто».
 */
private fun loadRecentMedia(context: Context, limit: Int = 300): List<MediaRow> {
    val rows = ArrayList<MediaRow>()
    fun collect(base: Uri, isVideo: Boolean) {
        val projection = if (isVideo) {
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DURATION,
            )
        } else {
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED,
            )
        }
        // Задача 74: без LIMIT в сортировке — на ряде прошивок (Android 14)
        // MediaProvider роняет весь запрос из-за LIMIT в sortOrder, и галерея
        // молча оказывалась пустой при живых снимках; предел берём выборкой
        // уже в памяти (как и сортировка по дате).
        val cursor = context.contentResolver.query(
            base,
            projection,
            null,
            null,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )
        cursor?.use {
            val idColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val sizeColumn = it.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val dateColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val durationColumn = if (isVideo) it.getColumnIndex(MediaStore.MediaColumns.DURATION) else -1
            while (it.moveToNext()) {
                val id = it.getLong(idColumn)
                val size = if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn) else 0L
                val duration = if (durationColumn >= 0 && !it.isNull(durationColumn)) {
                    it.getLong(durationColumn)
                } else {
                    0L
                }
                rows += MediaRow(
                    uri = ContentUris.withAppendedId(base, id),
                    isVideo = isVideo,
                    durationMs = duration,
                    sizeBytes = size,
                    dateAddedSec = it.getLong(dateColumn),
                )
            }
        }
    }
    val volumes = listOf(MediaStore.VOLUME_EXTERNAL_PRIMARY, MediaStore.VOLUME_EXTERNAL)
    for (volume in volumes) {
        runCatching {
            collect(MediaStore.Images.Media.getContentUri(volume), isVideo = false)
            collect(MediaStore.Video.Media.getContentUri(volume), isVideo = true)
        }.onFailure { error ->
            Log.w("ChatMediaPicker", "media query failed for volume=$volume: ${error.message}", error)
        }
        if (rows.isNotEmpty()) break
    }
    rows.sortByDescending { it.dateAddedSec }
    return rows.take(limit)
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
 * Доведено до телеграмного 2026-12-27 (п. T): долгая протяжка по сетке
 * выделяет диапазон, плитка камеры показывает живой превью-кадр, а для
 * выбранных видео над кнопкой отправки появляется выбор качества с
 * оценкой итогового размера.
 *
 * Без разрешения на медиа показывает объяснение и запасной путь через
 * системный выбор файла ([onFile]).
 */
@OptIn(ExperimentalFoundationApi::class)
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
    var videoQuality by remember { mutableStateOf(VideoQuality.HIGH) }

    // Протяжка диапазона: границы видимых ячеек в корневых координатах окна.
    // Индекс в сетке: 0 — плитка камеры, дальше media[index - 1].
    val cellBounds = remember { mutableStateMapOf<Int, Rect>() }
    var gridRootPos by remember { mutableStateOf(Offset.Zero) }
    var dragAnchor by remember { mutableStateOf<Int?>(null) }
    var dragBase by remember { mutableStateOf<List<MediaRow>>(emptyList()) }

    fun mediaIndexAt(rootPos: Offset): Int? {
        val gridIndex = cellBounds.entries.firstOrNull { it.value.contains(rootPos) }?.key ?: return null
        val mediaIndex = gridIndex - 1
        return mediaIndex.takeIf { it in media.indices }
    }

    fun applyDragRange(anchor: Int, current: Int) {
        val lo = minOf(anchor, current)
        val hi = maxOf(anchor, current)
        val base = dragBase
        val added = (lo..hi).asSequence()
            .mapNotNull { media.getOrNull(it) }
            .filter { it !in base }
            .sortedBy { kotlin.math.abs(media.indexOf(it) - anchor) }
            .toList()
        selected = base + added
    }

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
            onPicked(
                listOf(
                    ChatMediaPick(
                        uri = row.uri,
                        isVideo = row.isVideo,
                        videoQuality = if (row.isVideo) VideoQuality.HIGH else VideoQuality.ORIGINAL,
                    ),
                ),
            )
        }
    }

    // Оценка экономии по выбранным видео для подписи под пресетами качества.
    val qualityHint = remember(selected, videoQuality) {
        val videos = selected.filter { it.isVideo }
        if (videos.isEmpty() || videoQuality == VideoQuality.ORIGINAL) {
            null
        } else {
            val original = videos.sumOf { it.sizeBytes }
            val estimated = videos.sumOf { row ->
                VideoTranscoder.estimateBytes(row.sizeBytes, row.durationMs, videoQuality) ?: row.sizeBytes
            }
            if (original > 0 && estimated in 1 until original) {
                DiagnosticsReport.formatBytes(estimated) to DiagnosticsReport.formatBytes(original)
            } else {
                null
            }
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
                            onCamera = onCamera,
                            onFile = onFile,
                        )
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        media.isEmpty() -> Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                stringResource(R.string.chat_media_picker_empty),
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            ApuPremiumButton(
                                label = stringResource(R.string.chat_media_picker_camera),
                                icon = Icons.Filled.PhotoCamera,
                                onClick = onCamera,
                            )
                            Spacer(Modifier.height(8.dp))
                            ApuPremiumButton(
                                label = stringResource(R.string.chat_media_picker_system),
                                onClick = onFile,
                                style = DiagnosticsActionStyle.QUIET,
                            )
                        }
                        else -> LazyVerticalStaggeredGrid(
                            columns = StaggeredGridCells.Fixed(3),
                            modifier = Modifier.fillMaxWidth().weight(1f)
                                .onGloballyPositioned { gridRootPos = it.positionInRoot() }
                                .pointerInput(multiSelect, media) {
                                    if (multiSelect) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { offset ->
                                                val idx = mediaIndexAt(
                                                    Offset(gridRootPos.x + offset.x, gridRootPos.y + offset.y),
                                                )
                                                if (idx != null) {
                                                    dragAnchor = idx
                                                    dragBase = selected
                                                    applyDragRange(idx, idx)
                                                }
                                            },
                                            onDrag = { change, _ ->
                                                change.consume()
                                                val anchor = dragAnchor
                                                val idx = mediaIndexAt(
                                                    Offset(
                                                        gridRootPos.x + change.position.x,
                                                        gridRootPos.y + change.position.y,
                                                    ),
                                                )
                                                if (anchor != null && idx != null) applyDragRange(anchor, idx)
                                            },
                                            onDragEnd = { dragAnchor = null },
                                            onDragCancel = { dragAnchor = null },
                                        )
                                    }
                                },
                            contentPadding = PaddingValues(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalItemSpacing = 2.dp,
                        ) {
                            item {
                                // Камера — высокая плитка первой колонки, как в Telegram:
                                // staggered-сетка обтекает её остальными кадрами.
                                Box(
                                    Modifier.onGloballyPositioned { cellBounds[0] = it.boundsInRoot() },
                                ) {
                                    CameraTile(onCamera = onCamera)
                                }
                            }
                            itemsIndexed(
                                items = media,
                                key = { _, row -> row.uri.toString() },
                            ) { index, row ->
                                MediaCell(
                                    row = row,
                                    order = if (multiSelect) selected.indexOf(row).let { if (it >= 0) it + 1 else 0 } else 0,
                                    showBadge = multiSelect,
                                    onClick = { toggle(row) },
                                    onBounds = { cellBounds[index + 1] = it },
                                )
                            }
                        }
                    }
                    if (multiSelect && selected.any { it.isVideo }) {
                        VideoQualityRow(
                            quality = videoQuality,
                            onQuality = { videoQuality = it },
                            hint = qualityHint?.let { (estimated, original) ->
                                stringResource(
                                    R.string.chat_media_picker_quality_hint,
                                    estimated,
                                    original,
                                )
                            },
                        )
                    }
                    if (multiSelect && selected.isNotEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().padding(12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            ApuPremiumContentButton(
                                onClick = {
                                    onPicked(
                                        selected.map { row ->
                                            ChatMediaPick(
                                                uri = row.uri,
                                                isVideo = row.isVideo,
                                                videoQuality = if (row.isVideo) videoQuality else VideoQuality.ORIGINAL,
                                            )
                                        },
                                    )
                                },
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

/** Плитка камеры: с разрешением показывает живое превью, без — прежний градиент с иконкой. */
@Composable
private fun CameraTile(onCamera: () -> Unit) {
    val context = LocalContext.current
    val granted = remember(context) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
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
        if (granted) {
            CameraTilePreview(Modifier.fillMaxSize())
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PhotoCamera,
                    contentDescription = stringResource(R.string.chat_photo_take),
                    tint = Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
        } else {
            Icon(
                Icons.Filled.PhotoCamera,
                contentDescription = stringResource(R.string.chat_photo_take),
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.align(Alignment.Center).size(36.dp),
            )
        }
    }
}

/**
 * Живое превью камеры в плитке галереи — тем же приёмом, что и
 * `StoryCameraDialog`: PreviewView + bindToLifecycle. Плитка умирает
 * вместе с листом (или уезжает за экран), превью отвязывается в dispose.
 */
@Composable
private fun CameraTilePreview(modifier: Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val providerFuture = remember(context) { ProcessCameraProvider.getInstance(context) }
    DisposableEffect(lifecycleOwner, previewView) {
        var active = true
        var provider: ProcessCameraProvider? = null
        var previewUseCase: Preview? = null
        val listener = Runnable {
            if (active) {
                try {
                    val p = providerFuture.get()
                    provider = p
                    val selector = if (p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    } else {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    }
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    previewUseCase = preview
                    p.bindToLifecycle(lifecycleOwner, selector, preview)
                } catch (e: Exception) {
                    Log.w("ChatMediaPicker", "camera tile preview unavailable", e)
                }
            }
        }
        providerFuture.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose {
            active = false
            try {
                previewUseCase?.let { provider?.unbind(it) }
            } catch (e: Exception) {
                Log.w("ChatMediaPicker", "camera tile preview unbind failed", e)
            }
        }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}

/** Выбор качества видео: четыре пресета карточками-пилюлями, как в Telegram. */
@Composable
private fun VideoQualityRow(
    quality: VideoQuality,
    onQuality: (VideoQuality) -> Unit,
    hint: String?,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
        Text(
            stringResource(R.string.chat_media_picker_quality),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VideoQuality.entries.forEach { value ->
                val chosen = value == quality
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(
                            if (chosen) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                        )
                        .clickable { onQuality(value) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        stringResource(
                            when (value) {
                                VideoQuality.ORIGINAL -> R.string.chat_media_picker_quality_original
                                VideoQuality.HIGH -> R.string.chat_media_picker_quality_high
                                VideoQuality.MEDIUM -> R.string.chat_media_picker_quality_medium
                                VideoQuality.ECONOMY -> R.string.chat_media_picker_quality_economy
                            },
                        ),
                        color = if (chosen) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
        if (hint != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MediaPermissionContent(
    onAllow: () -> Unit,
    onCamera: () -> Unit,
    onFile: () -> Unit,
) {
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
        ApuPremiumButton(
            label = stringResource(R.string.chat_media_picker_allow),
            onClick = onAllow,
        )
        Spacer(Modifier.height(8.dp))
        ApuPremiumButton(
            label = stringResource(R.string.chat_media_picker_camera),
            icon = Icons.Filled.PhotoCamera,
            onClick = onCamera,
            style = DiagnosticsActionStyle.QUIET,
        )
        Spacer(Modifier.height(8.dp))
        ApuPremiumButton(
            label = stringResource(R.string.chat_media_picker_system),
            onClick = onFile,
            style = DiagnosticsActionStyle.QUIET,
        )
    }
}

@Composable
private fun MediaCell(
    row: MediaRow,
    order: Int,
    showBadge: Boolean,
    onClick: () -> Unit,
    onBounds: (Rect) -> Unit,
) {
    val context = LocalContext.current
    Box(
        Modifier.aspectRatio(1f)
            .clip(RoundedCornerShape(2.dp))
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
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
