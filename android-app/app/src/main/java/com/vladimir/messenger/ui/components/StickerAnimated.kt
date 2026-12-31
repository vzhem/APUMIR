package com.vladimir.messenger.ui.components

import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.IntSize
import com.vladimir.messenger.ui.motion.DecorClock
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.ui.res.stringResource

import com.vladimir.messenger.R

// =============================================================================
// STICKERANIMATED.KT - анимированный стикер любого вида (раунд 170)
// =============================================================================
// Gif и анимированный webp крутит Coil (декодеры приложения). Видео-стикер
// .webm (формат анимированных стикеров генераторов вроде vibesticker) рисуем
// покадрово: кадры один раз извлекает MediaMetadataRetriever в фоне, Compose
// перебирает их как зацикленную анимацию. Прозрачный фон webm восстанавливаем
// ключевым цветом - тёмная подложка кадра становится прозрачной.
// =============================================================================

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Максимальный размер кадра стикера: экономим память в сетках и лентах. */
private const val STICKER_FRAME_SIZE = 256

/** Кадры темнее этой яркости (0..255 по самому тёмному каналу) - фон кадра. */
private const val STICKER_KEY_THRESHOLD = 38

/** Кадры стикера и пауза, при которой цикл длится столько же, сколько само видео. */
private class StickerClip(val frames: List<Bitmap>, val frameDelayMs: Long)

/** LRU по байтам: вытесняется давно не показанный, а не случайный стикер. */
private val stickerFrameCache = object : LruCache<String, StickerClip>(
    (java.lang.Runtime.getRuntime().maxMemory() / 16).coerceAtMost(24L * 1024 * 1024).toInt(),
) {
    override fun sizeOf(key: String, value: StickerClip): Int =
        value.frames.sumOf { it.allocationByteCount }.coerceAtLeast(1)
}

/** Не больше двух извлечений сразу: MediaMetadataRetriever занимает декодер и память. */
private val stickerExtraction = Semaphore(2)

/**
 * Анимированный стикер из файла: gif/webp - через Coil (анимация родная),
 * webm - покадрово. Файлы библиотеки хранятся без расширения - вид определяем
 * по подписи содержимого.
 */
@Composable
fun StickerAnimated(
    file: File?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    picker: Boolean = false,
) {
    if (file == null || !file.isFile) return
    if (com.vladimir.messenger.data.sticker.StickerLibrary.isWebmFile(file)) {
        WebmStickerFrames(file = file, contentDescription = contentDescription, modifier = modifier, contentScale = contentScale, picker = picker)
    } else {
        MotionImage(
            model = file,
            sticker = true, picker = picker,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )
    }
}

@Composable
private fun WebmStickerFrames(
    file: File,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale,
    picker: Boolean,
) {
    val prefs = com.vladimir.messenger.ui.motion.animationPreferences()
    val animate = if (picker) prefs.stickerPicker else prefs.stickerChat
    val path = file.absolutePath
    // Статичный первый кадр тоже кэшируется: прокрутка не открывает видео заново.
    val key = remember(path, animate) { "$path|${file.lastModified()}|$animate" }
    var clip by remember(key) { mutableStateOf(stickerFrameCache.get(key)) }
    LaunchedEffect(key) {
        if (clip != null) return@LaunchedEffect
        clip = stickerExtraction.withPermit {
            stickerFrameCache.get(key) ?: withContext(Dispatchers.IO) { extractWebmFrames(file, animate) }
                ?.also { stickerFrameCache.put(key, it) }
        }
    }
    val shown = clip ?: return
    val index = remember(shown) { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(shown, owner) {
        if (shown.frames.size < 2) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                // Кадр вычисляется по общим часам: копии одного стикера идут синхронно.
                index.intValue = ((SystemClock.uptimeMillis() / shown.frameDelayMs) % shown.frames.size).toInt()
                delay(DecorClock.delayToNextTick(SystemClock.uptimeMillis(), shown.frameDelayMs))
            }
        }
    }
    val images = remember(shown) { shown.frames.map { it.asImageBitmap() } }
    // Смена кадра перерисовывает только этот слой, без рекомпозиции.
    val painter = remember(images) {
        object : Painter() {
            override val intrinsicSize = Size(images[0].width.toFloat(), images[0].height.toFloat())
            override fun DrawScope.onDraw() {
                drawImage(
                    images[index.intValue % images.size],
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                )
            }
        }
    }
    Image(
        painter = painter,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
    )
}

/** Извлечь кадры видео-стикера: равномерно по длине, с прозрачным фоном. */
private suspend fun extractWebmFrames(src: File, animate: Boolean): StickerClip? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(src.absolutePath)
        val durationMs = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: return null
        if (durationMs <= 0L) return null
        val count = if (animate) stickerFrameCount(durationMs) else 1
        val frames = ArrayList<Bitmap>(count)
        for (i in 0 until count) {
            currentCoroutineContext().ensureActive() // ушли с экрана — не декодируем дальше
            val atUs = durationMs * 1000L * i / count
            // API 27+: декодер сразу отдаёт уменьшенный кадр, без полноразмерной копии.
            val frame = (if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(
                    atUs, MediaMetadataRetriever.OPTION_CLOSEST, STICKER_FRAME_SIZE, STICKER_FRAME_SIZE,
                )
            } else {
                retriever.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST)
            }) ?: continue
            frames.add(prepareStickerFrame(frame))
        }
        if (frames.isEmpty()) null else StickerClip(frames, stickerFrameDelayMs(durationMs, frames.size))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

/** Уменьшить кадр и снять тёмную подложку -> прозрачный фон стикера. */
private fun prepareStickerFrame(frame: Bitmap): Bitmap {
    val scaled = scaleDown(frame, STICKER_FRAME_SIZE)
    return chromaKey(scaled)
}

private fun scaleDown(bmp: Bitmap, maxSize: Int): Bitmap {
    val largest = maxOf(bmp.width, bmp.height)
    if (largest <= maxSize) return bmp
    val scale = largest.toFloat() / maxSize
    val width = (bmp.width / scale).toInt().coerceAtLeast(1)
    val height = (bmp.height / scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bmp, width, height, true)
}

/** Тёмная подложка видео-кадра -> прозрачность (стикер парит в чате). */
private fun chromaKey(bmp: Bitmap): Bitmap {
    val safe = if (bmp.config == Bitmap.Config.HARDWARE) {
        bmp.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        bmp
    }
    val width = safe.width
    val height = safe.height
    val pixels = IntArray(width * height)
    safe.getPixels(pixels, 0, width, 0, 0, width, height)
    for (i in pixels.indices) {
        val color = pixels[i]
        val red = (color shr 16) and 0xFF
        val green = (color shr 8) and 0xFF
        val blue = color and 0xFF
        if (maxOf(red, green, blue) < STICKER_KEY_THRESHOLD) {
            pixels[i] = 0
        }
    }
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    out.setPixels(pixels, 0, width, 0, 0, width, height)
    return out
}


/** Полноэкранный просмотр стикера (раунд 172): анимация НЕ прерывается. */
@Composable
fun StickerViewer(file: File?, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
        ),
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.86f))
                .clickable(onClick = onDismiss),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            StickerAnimated(
                file = file,
                contentDescription = stringResource(R.string.sticker_cd),
                contentScale = ContentScale.Fit,
                // Раунд 191: тап должен УВЕЛИЧИВАТЬ стикер. Раньше здесь был
                // только sizeIn (потолок 320 dp), а Image сворачивался в
                // натуральный размер кадра (~100 dp) - получалось «как в
                // каталоге», меньше, чем в чате. Теперь задаём точный размер:
                // почти вся ширина экрана (на планшете - до 480 dp).
                modifier = Modifier
                    .sizeIn(maxWidth = 480.dp, maxHeight = 480.dp)
                    .fillMaxWidth(0.97f)
                    .aspectRatio(1f),
            )
        }
    }
}
