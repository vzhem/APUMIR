package com.vladimir.messenger.ui.screens.library

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.swarm.StoragePolicy
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.ApuPremiumDialog
import com.vladimir.messenger.ui.components.AvatarBitmaps
import com.vladimir.messenger.ui.components.PhotoSource
import com.vladimir.messenger.ui.components.PhotoViewer
import java.net.URLConnection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Медиатека телефона: фото сеткой, видео и файлы списком — как «Медиа» в
 * Telegram. Всё здесь уже лежит на телефоне и открывается сразу; долгое
 * нажатие включает выбор, лишнее удаляется с подтверждением. Автоматика
 * отсюда ничего не убирает: живёт, пока владелец сам не удалит.
 */
/** Режимы тела медиатеки: свои вкладки (весь экран) или одна секция (страница группы). */
enum class LibrarySection { TABS, MEDIA, FILES }

/**
 * Отдельный экран медиатеки: каркас с шапкой. Тело — [MediaLibraryBody]:
 * то же самое тело живёт вкладками «Медиа» и «Файлы» на странице группы.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaLibraryScreen(
    onBackClick: () -> Unit,
    viewModel: MediaLibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = remember(state.items) { state.items.filter { it.kind == LibraryKind.PHOTO } }
    val videos = remember(state.items) { state.items.filter { it.kind == LibraryKind.VIDEO } }
    val files = remember(state.items) { state.items.filter { it.kind == LibraryKind.FILE } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = if (viewModel.groupId != null) {
                                stringResource(R.string.library_group_title)
                            } else {
                                stringResource(R.string.library_title)
                            }
                        )
                        Text(
                            text = stringResource(
                                R.string.library_counts,
                                photos.size, videos.size, files.size,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_cancel),
                        )
                    }
                },
            )
        },
    ) { padding ->
        MediaLibraryBody(
            section = LibrarySection.TABS,
            modifier = Modifier.padding(padding),
            viewModel = viewModel,
        )
    }
}

/**
 * Тело медиатеки: сетка фотографий, список файлов и выбор с удалением.
 * В режиме [LibrarySection.TABS] показывает собственные вкладки
 * Фото/Видео/Файлы; MEDIA — смешанную сетку фото+видео (страница группы,
 * как вкладка «Медиа» в Telegram); FILES — только документы.
 */
@Composable
fun MediaLibraryBody(
    section: LibrarySection,
    modifier: Modifier = Modifier,
    viewModel: MediaLibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var tab by remember { mutableStateOf(LibraryKind.PHOTO) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    var noFullFileFor by remember { mutableStateOf<LibraryItem?>(null) }

    val photos = remember(state.items) { state.items.filter { it.kind == LibraryKind.PHOTO } }
    val videos = remember(state.items) { state.items.filter { it.kind == LibraryKind.VIDEO } }
    val files = remember(state.items) { state.items.filter { it.kind == LibraryKind.FILE } }
    val mediaItems = remember(state.items) {
        state.items.filter { it.kind == LibraryKind.PHOTO || it.kind == LibraryKind.VIDEO }
    }
    val viewerItems = remember(mediaItems) {
        mediaItems.filter {
            it.kind == LibraryKind.PHOTO && (it.openFile ?: it.thumbFile) != null
        }
    }

    fun toggle(item: LibraryItem) {
        selected = if (item.key in selected) selected - item.key else selected + item.key
    }

    fun onTap(item: LibraryItem) {
        if (selected.isNotEmpty()) {
            toggle(item)
            return
        }
        when (item.kind) {
            LibraryKind.PHOTO -> {
                val index = viewerItems.indexOf(item)
                when {
                    index >= 0 -> viewerIndex = index
                    item.downloadable -> {
                        viewModel.requestGroupDownload(item)
                        Toast.makeText(
                            context,
                            context.getString(R.string.library_download_started),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    else -> noFullFileFor = item
                }
            }
            else -> {
                if (item.openFile != null) {
                    openExternally(context, item) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.library_open_failed),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                } else if (item.downloadable) {
                    viewModel.requestGroupDownload(item)
                    Toast.makeText(
                        context,
                        context.getString(R.string.library_download_started),
                        Toast.LENGTH_LONG,
                    ).show()
                } else {
                    noFullFileFor = item
                }
            }
        }
    }

    fun onLongPress(item: LibraryItem) {
        if (selected.isEmpty()) selected = setOf(item.key) else toggle(item)
    }

    // Вернулись на экран (например, файл докачался в фоне) — перечитаем список.
    var resumedOnce by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        if (resumedOnce) viewModel.reload()
        resumedOnce = true
        onPauseOrDispose { }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (section == LibrarySection.TABS) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LibraryTabChip(
                        label = stringResource(R.string.library_tab_photos),
                        count = photos.size,
                        chosen = tab == LibraryKind.PHOTO,
                        onClick = { tab = LibraryKind.PHOTO },
                    )
                    LibraryTabChip(
                        label = stringResource(R.string.library_tab_videos),
                        count = videos.size,
                        chosen = tab == LibraryKind.VIDEO,
                        onClick = { tab = LibraryKind.VIDEO },
                    )
                    LibraryTabChip(
                        label = stringResource(R.string.library_tab_files),
                        count = files.size,
                        chosen = tab == LibraryKind.FILE,
                        onClick = { tab = LibraryKind.FILE },
                    )
                }
            }
            when {
                state.loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                section == LibrarySection.MEDIA -> PhotoLibraryGrid(
                    items = mediaItems,
                    selected = selected,
                    emptyTitleRes = R.string.library_empty_media,
                    onTap = { item -> onTap(item) },
                    onLongPress = { item -> onLongPress(item) },
                )
                section == LibrarySection.FILES -> FileLibraryList(
                    items = files,
                    kind = LibraryKind.FILE,
                    selected = selected,
                    onTap = { item -> onTap(item) },
                    onLongPress = { item -> onLongPress(item) },
                )
                tab == LibraryKind.PHOTO -> PhotoLibraryGrid(
                    items = photos,
                    selected = selected,
                    onTap = { item -> onTap(item) },
                    onLongPress = { item -> onLongPress(item) },
                )
                else -> FileLibraryList(
                    items = if (tab == LibraryKind.VIDEO) videos else files,
                    kind = tab,
                    selected = selected,
                    onTap = { item -> onTap(item) },
                    onLongPress = { item -> onLongPress(item) },
                )
            }
        }

        if (selected.isNotEmpty()) {
            Surface(
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.library_selected, selected.size),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    ApuPremiumButton(
                        label = stringResource(R.string.action_delete),
                        icon = Icons.Filled.Delete,
                        onClick = { confirmDelete = true },
                        enabled = !state.deleting,
                    )
                    IconButton(onClick = { selected = emptySet() }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.action_cancel),
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        val chosen = state.items.filter { it.key in selected }
        ApuPremiumDialog(
            title = stringResource(R.string.library_delete_title),
            onDismiss = { confirmDelete = false },
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                confirmDelete = false
                viewModel.delete(chosen)
                selected = emptySet()
            },
        ) {
            Text(
                stringResource(
                    R.string.library_delete_text,
                    chosen.size,
                    StoragePolicy.format(chosen.sumOf { it.sizeBytes }),
                )
            )
        }
    }

    if (noFullFileFor != null) {
        ApuPremiumDialog(
            title = stringResource(R.string.library_no_full_file_title),
            onDismiss = { noFullFileFor = null },
            confirmLabel = stringResource(R.string.library_ok),
            onConfirm = { noFullFileFor = null },
            dismissLabel = null,
        ) {
            Text(stringResource(R.string.library_no_full_file_text))
        }
    }

    val index = viewerIndex
    if (index != null && viewerItems.isNotEmpty()) {
        PhotoViewer(
            photos = viewerItems.mapNotNull {
                (it.openFile ?: it.thumbFile)?.let { file -> PhotoSource.File(file.absolutePath) }
            },
            initialIndex = index,
            onDismiss = { viewerIndex = null },
        )
    }
}

@Composable
private fun LibraryTabChip(
    label: String,
    count: Int,
    chosen: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = chosen,
        onClick = onClick,
        label = { Text("$label $count") },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoLibraryGrid(
    items: List<LibraryItem>,
    selected: Set<String>,
    @androidx.annotation.StringRes emptyTitleRes: Int = R.string.library_empty_photos,
    onTap: (LibraryItem) -> Unit,
    onLongPress: (LibraryItem) -> Unit,
) {
    if (items.isEmpty()) {
        LibraryEmpty(emptyTitleRes)
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(items, key = { it.key }) { item ->
            val chosen = item.key in selected
            Box(
                modifier = Modifier
                    .aspectRatio(1f)
                    .then(
                        if (chosen) {
                            Modifier.border(3.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            Modifier
                        },
                    )
                    .combinedClickable(
                        onClick = { onTap(item) },
                        onLongClick = { onLongPress(item) },
                    )
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                LibraryThumb(item = item, modifier = Modifier.fillMaxSize())
                if (item.kind == LibraryKind.VIDEO) {
                    Icon(
                        imageVector = Icons.Filled.PlayCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .size(22.dp),
                    )
                }
                if (chosen) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .size(22.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileLibraryList(
    items: List<LibraryItem>,
    kind: LibraryKind,
    selected: Set<String>,
    onTap: (LibraryItem) -> Unit,
    onLongPress: (LibraryItem) -> Unit,
) {
    if (items.isEmpty()) {
        LibraryEmpty(
            if (kind == LibraryKind.VIDEO) {
                R.string.library_empty_videos
            } else {
                R.string.library_empty_files
            },
        )
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(items, key = { it.key }) { item ->
            val chosen = item.key in selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = { onTap(item) },
                        onLongClick = { onLongPress(item) },
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            MaterialTheme.shapes.small,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    LibraryThumb(item = item, modifier = Modifier.fillMaxSize())
                    if (item.kind == LibraryKind.VIDEO && item.thumbFile == null) {
                        Icon(
                            imageVector = Icons.Filled.PlayCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                ) {
                    Text(
                        text = item.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        // Строка списка лежит прямо на обоях страницы группы:
                        // тема обязательна, иначе на тёмной — чёрный текст (72).
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${StoragePolicy.format(item.sizeBytes)} • ${formatLibraryDate(item.atMs)}",
                        maxLines = 1,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (chosen) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryEmpty(@androidx.annotation.StringRes titleRes: Int) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleMedium,
            // Тело живёт и на странице группы (обои): без явного цвета
            // заголовок пустоты на тёмной теме — чёрный на тёмном (задача 72).
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.library_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** Миниатюра файла: готовая картинка из кэша сразу, потом — декод в фоне. */
@Composable
private fun LibraryThumb(item: LibraryItem, modifier: Modifier = Modifier) {
    val path = (item.thumbFile ?: item.openFile)?.absolutePath
    var bitmap by remember(path) {
        mutableStateOf(AvatarBitmaps.cachedFile(path, sampleSize = 4))
    }
    if (bitmap == null && path != null) {
        LaunchedEffect(path) {
            bitmap = AvatarBitmaps.loadFile(path, sampleSize = 4)
        }
    }
    val decoded: Bitmap? = bitmap
    if (decoded != null) {
        Image(
            bitmap = decoded.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Icon(
            imageVector = when (item.kind) {
                LibraryKind.PHOTO -> Icons.Filled.BrokenImage
                LibraryKind.VIDEO -> Icons.Filled.PlayCircle
                LibraryKind.FILE -> Icons.Filled.InsertDriveFile
            },
            contentDescription = null,
            modifier = Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun formatLibraryDate(atMs: Long): String {
    val formatter = remember { SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()) }
    return formatter.format(Date(atMs))
}

/** Открыть видео/документ системным просмотрщиком — файл уже на телефоне. */
private fun openExternally(context: Context, item: LibraryItem, onFailed: () -> Unit) {
    val file = item.openFile ?: return
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: run {
        onFailed()
        return
    }
    val mime = item.mediaType.takeIf { it.isNotBlank() }
        ?: URLConnection.guessContentTypeFromName(item.title)
        ?: "*/*"
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(intent) }.onFailure { onFailed() }
}
