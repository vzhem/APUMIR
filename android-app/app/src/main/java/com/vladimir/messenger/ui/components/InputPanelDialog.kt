package com.vladimir.messenger.ui.components

import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
// =============================================================================
// INPUTPANEDIALOG.KT - единая панель ввода (раунд 138)
// =============================================================================
// Просьба владельца: при нажатии на кнопку появляется ОБЛАКО с тремя
// разделами в одном пузыре - «Эмодзи», «Гиф», «Стикеры»; а когда листаешь
// содержимое вниз, сверху горизонтально листаются пузыри РАЗДЕЛОВ (у каждого
// своя иконка), и активный раздел подсвечивается - как в привычных
// мессенджерах. Нажатие на пузырь прокручивает содержимое к этому разделу.
//
// Разделы:
//  - Эмодзи - категории из EmojiCatalog, выбор вставляет эмодзи в поле ввода;
//  - Гиф - тот же единый каталог сети (GifCatalogBody, раунд 127);
//  - Стикеры - «Недавние» и «Мои» (StickerLibrary), выбор отправляет стикер
//    в чат картинкой; «+» добавляет свой из хранилища телефона.
// =============================================================================

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items as gridEntries
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.vladimir.messenger.data.gif.GifItem
import com.vladimir.messenger.data.gif.GifLibEntry
import com.vladimir.messenger.data.gif.SwarmGif
import com.vladimir.messenger.data.sticker.StickerLibrary
import com.vladimir.messenger.ui.components.EmojiCatalog
import kotlinx.coroutines.launch

/** Разделы главного ряда панели. */
private const val SECTION_EMOJI = "emoji"
private const val SECTION_GIF = "gif"
private const val SECTION_STICKERS = "stickers"

/**
 * Единая панель ввода: пузырь в стиле APU (золотая рамка, наша подложка)
 * с тремя главными пузырями-разделами и горизонтальной лентой пузырей
 * подразделов, следящей за прокруткой.
 *
 * @param onOpened панель открылась - экран может перечитать списки.
 */
@Composable
fun InputPanelDialog(
    // ── Гиф: те же параметры, что у каталога (GifCatalogBody) ──
    myGifs: List<GifLibEntry>,
    swarmGifs: List<SwarmGif>,
    swarmStatus: String?,
    items: List<GifItem>,
    next: String,
    loading: Boolean,
    error: String?,
    /** Раунд 192: мягкое сообщение (сохранённое при перегрузке сервера). */
    notice: String? = null,
    onSearch: (String) -> Unit,
    onMore: () -> Unit,
    onAttach: (GifItem) -> Unit,
    onAttachLocal: (GifLibEntry) -> Unit,
    onRequestSwarm: (SwarmGif) -> Unit,
    onRequestThumbs: (List<SwarmGif>) -> Unit = {},
    onAddOwnGif: (android.net.Uri) -> Unit = {},
    // ── Стикеры ──
    stickers: List<StickerLibrary.StickerEntry>,
    stickerRecents: List<StickerLibrary.StickerEntry>,
    swarmStickers: List<com.vladimir.messenger.data.sticker.SwarmSticker> = emptyList(),
    onSticker: (StickerLibrary.StickerEntry) -> Unit,
    onAddSticker: (android.net.Uri) -> Unit,
    /** Раунд 165: альбом стикеров архивом .zip - в библиотеку. */
    onAddStickerZip: (android.net.Uri) -> Unit = {},
    /** Выбрали стикер из сети - скачать тихо у хранителей и отправить. */
    onRequestSwarmSticker: (com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit = {},
    /** Раунд 174: удалить свой стикер из библиотеки и сети. */
    onRemoveSticker: ((com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry) -> Unit)? = null,
    /** Раунд 206: пустые плитки тихо докачиваются сами при открытии панели. */
    onAutoFetchSticker: (com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit = {},
    /** Раунд 206: «обновить» (↻) - повторная просьба ВСЕМ держателям сети. */
    onRetryFetchSticker: (com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit = {},
    /** Раунд 174: удалить свою гифку из библиотеки и сети. */
    onRemoveGif: ((com.vladimir.messenger.data.gif.GifLibEntry) -> Unit)? = null,
    // ── Эмодзи ──
    onEmoji: (String) -> Unit,
    onOpened: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) { onOpened() }
    var section by remember { mutableStateOf(SECTION_GIF) }
    val gold = MaterialTheme.colorScheme.primary

    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(24.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(
                    width = 2.dp,
                    brush = Brush.verticalGradient(listOf(gold, gold.copy(alpha = 0.35f))),
                    shape = shape,
                )
                .background(MaterialTheme.colorScheme.surface),
        ) {
            // Наша подложка внутри пузыря + лёгкая вуаль для читаемости.
            Box(modifier = Modifier.matchParentSize()) {
                ChatWallpaper()
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Закрыть можно и без системного жеста, в том числе в лаунчере.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ApuHeaderButton(
                        icon = Icons.Default.Close,
                        contentDescription = stringResource(R.string.action_close),
                        onClick = onDismiss,
                        size = 48.dp,
                    )
                }
                // ── Главный ряд: три пузыря разделов ──
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionPill(
                        icon = "😀",
                        label = stringResource(R.string.input_emoji),
                        selected = section == SECTION_EMOJI,
                        onClick = { section = SECTION_EMOJI },
                        modifier = Modifier.weight(1f),
                    )
                    SectionPill(
                        icon = "🎞",
                        label = stringResource(R.string.input_gif),
                        selected = section == SECTION_GIF,
                        onClick = { section = SECTION_GIF },
                        modifier = Modifier.weight(1f),
                    )
                    SectionPill(
                        icon = "🧩",
                        label = stringResource(R.string.sv_stickers),
                        selected = section == SECTION_STICKERS,
                        onClick = { section = SECTION_STICKERS },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (section == SECTION_EMOJI) {
                    EmojiSection(onEmoji = onEmoji)
                } else if (section == SECTION_GIF) {
                    GifCatalogBody(
                        myGifs = myGifs,
                        swarmGifs = swarmGifs,
                        swarmStatus = swarmStatus,
                        items = items,
                        next = next,
                        loading = loading,
                        error = error,
                        notice = notice,
                        onSearch = onSearch,
                        onMore = onMore,
                        onAttach = onAttach,
                        onAttachLocal = onAttachLocal,
                        onRequestSwarm = onRequestSwarm,
                        onRequestThumbs = onRequestThumbs,
                        onAddOwnGif = onAddOwnGif,
                        onRemoveOwnGif = onRemoveGif,
                    )
                } else {
                    StickerSection(
                        stickers = stickers,
                        recents = stickerRecents,
                        swarm = swarmStickers,
                        swarmStatus = swarmStatus,
                        onSticker = onSticker,
                        onAddSticker = onAddSticker,
                        onAddStickerZip = onAddStickerZip,
                        onRequestSwarmSticker = onRequestSwarmSticker,
                        onRemoveSticker = onRemoveSticker,
                        onAutoFetchSticker = onAutoFetchSticker,
                        onRetryFetchSticker = onRetryFetchSticker,
                    )
                }
            }
        }
    }
}

/** Пузырь раздела в главном ряду: иконка + подпись, выбранный подсвечен. */
@Composable
private fun SectionPill(
    icon: String,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val background = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .border(
                1.dp,
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                },
                RoundedCornerShape(16.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(icon, fontSize = 18.sp)
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            // Раунд 205: подпись раздела не переносится посреди слова
            // («Стикер/ы», «Эмодзи/и» на узком экране - владелец, скрин).
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Раздел «Эмодзи»: лента пузырей категорий сверху (следит за прокруткой,
 * нажатие прокручивает к категории) и сетка с заголовками категорий.
 */
@Composable
private fun EmojiSection(onEmoji: (String) -> Unit) {
    val categories = EmojiCatalog.categories
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    // Индекс первой ячейки каждой категории в сетке (заголовок + эмодзи).
    val starts = remember(categories) {
        var index = 0
        categories.map { category ->
            val start = index
            index += 1 + category.emojis.size
            start
        }
    }
    // Активная категория - по первой видимой ячейке сетки (раунд 138:
    // листаешь вниз - пузырь сверху перескакивает сам).
    val current by remember {
        derivedStateOf {
            var active = 0
            for (k in starts.indices) {
                if (gridState.firstVisibleItemIndex >= starts[k]) active = k
            }
            active
        }
    }
    SubPillRow(
        pills = categories.map { SubPill(icon = it.icon, label = stringResource(it.nameRes)) },
        current = current,
        onSelect = { k -> scope.launch { gridState.scrollToItem(starts[k]) } },
    )
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(8),
        modifier = Modifier
            .fillMaxWidth()
            .height(360.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        categories.forEachIndexed { k, category ->
            item(key = "h$k", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(category.nameRes),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
                )
            }
            items(
                count = category.emojis.size,
                key = { i -> "e$k-$i" },
            ) { i ->
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onEmoji(category.emojis[i]) },
                    contentAlignment = Alignment.Center,
                ) {
                    ShinyEmoji(
                        emoji = category.emojis[i],
                        fontSize = 26.sp,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
        }
    }
}

/**
 * Раздел «Стикеры»: пузыри паков («Недавние», «Мои») сверху - следят за
 * прокруткой; в сетке заголовок пака, его стикеры и ячейка «+» для
 * добавления своего из хранилища.
 */
@Composable
private fun StickerSection(
    stickers: List<StickerLibrary.StickerEntry>,
    recents: List<StickerLibrary.StickerEntry>,
    swarm: List<com.vladimir.messenger.data.sticker.SwarmSticker>,
    swarmStatus: String?,
    onSticker: (StickerLibrary.StickerEntry) -> Unit,
    onAddSticker: (android.net.Uri) -> Unit,
    onAddStickerZip: (android.net.Uri) -> Unit = {},
    onRequestSwarmSticker: (com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit,
    /** Раунд 174: долгое нажатие на стикер в «Мои» - удалить из сети. */
    onRemoveSticker: ((com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry) -> Unit)? = null,
    /** Раунд 206: тихая докачка пустых плиток (сам, при открытии). */
    onAutoFetchSticker: (com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit = {},
    /** Раунд 206: «обновить» (↻) - повторная просьба ВСЕМ держателям. */
    onRetryFetchSticker: (com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit = {},
) {
    // Раунд 174: подтверждение удаления стикера из библиотеки и сети.
    var removeCandidate by remember { mutableStateOf<com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry?>(null) }
    if (removeCandidate != null) {
        ApuSettingsDialog(
            onDismissRequest = { removeCandidate = null },
            title = { Text(stringResource(R.string.input_del_sticker_q)) },
            text = {
                Text(
                    stringResource(R.string.ipd_sticker_delete_msg),
                )
            },
            confirmButton = {
                ApuTextAction(
                    label = stringResource(R.string.action_delete),
                    onClick = {
                        val entry = removeCandidate
                        removeCandidate = null
                        if (entry != null) onRemoveSticker?.invoke(entry)
                    },
                    danger = true,
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { removeCandidate = null })
            },
        )
    }
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val panelContext = androidx.compose.ui.platform.LocalContext.current
    // Миниатюры приезжают тихо - тик заставляет сетку перечитать кэш.
    val thumbTick by remember {
        StickerLibrary.thumbArrivalsFlow()
    }.collectAsState("")
    // Раунд 206: пустые плитки сами просятся домой - тихо докачиваем из
    // роя (владелец: «если пустые - автоматически подгрузились»). Мерно,
    // с паузой; повторные вызовы дедуплицируются паузой want-запросов.
    androidx.compose.runtime.LaunchedEffect(stickers, recents, swarm, thumbTick) {
        val missing = (recents + stickers)
            .filter { !it.file.isFile }
            .mapNotNull { entry -> swarm.firstOrNull { it.sha256 == entry.sha256 } }
            .take(8)
        missing.forEach { target ->
            onAutoFetchSticker(target)
            kotlinx.coroutines.delay(600)
        }
    }
    // Три пака: Недавние, Мои, Из сети. Сверху сетки - две кнопки «+»,
    // поэтому «Недавние» начинаются с индекса 2 (раунд 170: кнопки вверху,
    // чтобы их не искали под сотней стикеров).
    val recentsStart = 2
    val myStart = 3 + maxOf(recents.size, 1)
    val swarmStart = myStart + 1 + stickers.size
    val groups = listOf(
        Triple("🕘", stringResource(R.string.input_recent), recentsStart),
        Triple("📦", stringResource(R.string.input_mine), myStart),
        Triple("🕸", stringResource(R.string.input_from_net), swarmStart),
    )
    val current by remember {
        derivedStateOf {
            when {
                gridState.firstVisibleItemIndex >= swarmStart -> 2
                gridState.firstVisibleItemIndex >= myStart -> 1
                else -> 0
            }
        }
    }
    SubPillRow(
        pills = groups.map { SubPill(icon = it.first, label = it.second) },
        current = current,
        onSelect = { k -> scope.launch { gridState.scrollToItem(groups[k].third) } },
    )
    val pickSticker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri -> if (uri != null) onAddSticker(uri) }
    // Раунд 165: альбом .zip - в библиотеку все картинки архива.
    val pickStickerZip = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri -> if (uri != null) onAddStickerZip(uri) }
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(5),
        modifier = Modifier
            .fillMaxWidth()
            .height(360.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(vertical = 4.dp),
    ) {
        item(key = "add", span = { GridItemSpan(maxLineSpan) }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .clickable { pickSticker.launch("*/*") }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text("+", fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.input_add_sticker),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        item(key = "zip", span = { GridItemSpan(maxLineSpan) }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .clickable { pickStickerZip.launch("*/*") }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text("+", fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.input_add_album),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        item(key = "hr", span = { GridItemSpan(maxLineSpan) }) {
            Text(
                stringResource(R.string.input_recent),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
            )
        }
        if (recents.isEmpty()) {
            item(key = "hr-empty", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(R.string.input_empty_recent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
        // Раунд 205: плитки без файла - докачка из сети (владелец: «есть
        // не загружаемые стикеры» - пустые клетки в Недавних и Моих).
        rowStickers(recents, "r", onSticker, swarm = swarm, tick = thumbTick,
            onRequestSwarmSticker = onRequestSwarmSticker,
            onRetryFetchSticker = onRetryFetchSticker)
        item(key = "hm", span = { GridItemSpan(maxLineSpan) }) {
            Text(
                stringResource(R.string.input_my_stickers),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
            )
        }
        rowStickers(stickers, "m", onSticker, onRemove = { removeCandidate = it },
            swarm = swarm, tick = thumbTick,
            onRequestSwarmSticker = onRequestSwarmSticker,
            onRetryFetchSticker = onRetryFetchSticker)
        item(key = "hs", span = { GridItemSpan(maxLineSpan) }) {
            Text(
                stringResource(R.string.input_from_net),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
            )
        }
        if (!swarmStatus.isNullOrEmpty()) {
            item(key = "hs-status", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    swarmStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                )
            }
        }
        if (swarm.isEmpty()) {
            item(key = "hs-empty", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(R.string.input_empty_net),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
        // Стикеры из роя: миниатюра с хранителя или заглушка; нажатие -
        // тихо скачать у трёх хранителей и отправить в чат.
        gridEntries(
            swarm,
            key = { "sw-$thumbTick-${it.sha256}" },
        ) { item ->
            val thumb = remember(item.sha256, thumbTick) {
                StickerLibrary.tinyThumbFile(panelContext, item.sha256)
            }
            Box(
                modifier = Modifier
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                    .clickable { onRequestSwarmSticker(item) },
                contentAlignment = Alignment.Center,
            ) {
                // Раунд 172: чей-то стикер, уже лежащий на телефоне,
                // показывается живой анимацией; иначе - jpeg-миниатюра.
                val localSticker = remember(item.sha256, thumbTick) {
                    StickerLibrary.libraryFile(panelContext, item.sha256)
                }
                if (localSticker != null) {
                    StickerAnimated(
                        picker = true,
                        file = localSticker,
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .padding(4.dp),
                    )
                } else if (thumb != null) {
                    MotionImage(
                        model = thumb,
                        sticker = true, picker = true,
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .padding(4.dp),
                    )
                } else {
                    Text(
                        "🧩",
                        fontSize = 22.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Стикеры одного пака в сетке. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun androidx.compose.foundation.lazy.grid.LazyGridScope.rowStickers(
    entries: List<StickerLibrary.StickerEntry>,
    prefix: String,
    onSticker: (StickerLibrary.StickerEntry) -> Unit,
    /** Раунд 174: долгое нажатие - удалить (только для «Моих»). */
    onRemove: ((StickerLibrary.StickerEntry) -> Unit)? = null,
    /** Раунд 205: каталог «Из сети» - где искать holders для докачки. */
    swarm: List<com.vladimir.messenger.data.sticker.SwarmSticker> = emptyList(),
    /** Тик прибытия миниатюр - пересчитывать «файл на месте?». */
    tick: String = "",
    /** Раунд 205: докачать стикер у хранителей. */
    onRequestSwarmSticker: ((com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit)? = null,
    /** Раунд 206: «обновить» - повторная просьба ВСЕМ держателям сети. */
    onRetryFetchSticker: ((com.vladimir.messenger.data.sticker.SwarmSticker) -> Unit)? = null,
) {
    gridEntries(
        entries,
        key = { "$prefix-${it.sha256}" },
    ) { entry ->
        // Раунд 205: файла может не быть (чистили хранилище, перенос,
        // сбой) - раньше такая плитка была просто ПУСТОЙ клеткой.
        val fileOk = remember(entry.sha256, tick) { entry.file.isFile }
        val swarmMatch = remember(entry.sha256, tick) {
            swarm.firstOrNull { it.sha256 == entry.sha256 }
        }
        val canFetch = fileOk || (swarmMatch != null && onRequestSwarmSticker != null)
        val cellModifier = if (onRemove != null) {
            Modifier
                .aspectRatio(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                .combinedClickable(
                    onClick = { if (fileOk) onSticker(entry) },
                    onLongClick = { onRemove(entry) },
                )
        } else {
            Modifier
                .aspectRatio(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                .clickable(enabled = canFetch) {
                    val remote = swarmMatch
                    if (fileOk) {
                        onSticker(entry)
                    } else if (remote != null) {
                        onRequestSwarmSticker?.invoke(remote)
                    }
                }
        }
        Box(
            modifier = cellModifier,
            contentAlignment = Alignment.Center,
        ) {
            if (fileOk) {
                // Раунд 170: анимированные стикеры (gif/webp/webm) живут в сетке.
                StickerAnimated(
                    picker = true,
                    file = entry.file,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .padding(4.dp),
                )
            } else {
                // Раунд 205: нет файла - миниатюра с хранителя (полупрозрачная)
                // и значок докачки; нажатие качает у хранителей роя.
                val panelCtx = androidx.compose.ui.platform.LocalContext.current
                val thumb = remember(entry.sha256, tick) {
                    StickerLibrary.tinyThumbFile(panelCtx, entry.sha256)
                }
                if (thumb != null) {
                    MotionImage(
                        model = thumb,
                        sticker = true, picker = true,
                        contentDescription = entry.name,
                        contentScale = ContentScale.Fit,
                        alpha = 0.45f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .padding(4.dp),
                    )
                } else {
                    Text(
                        "🧩",
                        fontSize = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (canFetch && swarmMatch != null && onRetryFetchSticker != null) {
                    // Раунд 206: пузырь «обновить» со стрелкой по кругу -
                    // повторная просьба ВСЕМ держателям сети (владелец).
                    Text(
                        "↻",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(3.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape)
                            .clickable { onRetryFetchSticker(swarmMatch) }
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                } else if (!canFetch) {
                    Text(
                        "×",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp),
                    )
                }
            }
        }
    }
}

/** Пузырь подраздела в горизонтальной ленте. */
private data class SubPill(val icon: String, val label: String)

/** Горизонтальная лента пузырей подразделов: активный подсвечен. */
@Composable
private fun SubPillRow(
    pills: List<SubPill>,
    current: Int,
    onSelect: (Int) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        rowItems(pills) { pill ->
            val index = pills.indexOf(pill)
            val selected = index == current
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                        },
                    )
                    .border(
                        1.dp,
                        if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        },
                        RoundedCornerShape(14.dp),
                    )
                    .clickable { onSelect(index) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(pill.icon, fontSize = 16.sp)
                Spacer(Modifier.width(6.dp))
                Text(
                    pill.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}
