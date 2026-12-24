package com.vladimir.messenger.ui.components

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vladimir.messenger.R
import com.vladimir.messenger.data.photo.ChatPhotoEncoder
import com.vladimir.messenger.data.photo.PhotoEdit
import com.vladimir.messenger.data.file.FileTransferRouter
import com.vladimir.messenger.util.PhotoCaption
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Что человек сделал с фото и что он к нему подписал. */
data class ComposedPhoto(
    /** Готовый JPEG — уже обрезанный, повёрнутый и сжатый. */
    val bytes: ByteArray,
    /** Подпись под фото; пустая строка — без подписи. */
    val caption: String,
    /**
     * Человек ничего не правил: тогда исходный файл можно отдать как есть,
     * без повторного сжатия — так качество не теряется совсем.
     */
    val untouched: Boolean = false,
)

/**
 * Фото в чат: правка и подпись перед отправкой (владелец 2026-12-24: «чтобы
 * можно было прям из чата сделать фотографию и прикрепить её подписать
 * комментарий и отправить. Также после фото чтобы до отправки можно было
 * обрезать повернуть и другие функции редактирования»).
 *
 * На экране ровно то, что уедет собеседнику: и предпросмотр, и готовый кадр
 * собирает один и тот же [PhotoEdit.render], а размер внизу — настоящий размер
 * файла после сжатия, а не обещание.
 */
@Composable
internal fun ChatPhotoComposerDialog(
    source: Bitmap,
    onCancel: () -> Unit,
    onSend: (ComposedPhoto) -> Unit,
) {
    var state by remember(source) { mutableStateOf(PhotoEdit.State()) }
    var caption by remember(source) { mutableStateOf("") }
    var ready by remember(source) { mutableStateOf<Bitmap?>(null) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onCancel)

    // Поворот и отражение меняют сам снимок, поэтому база пересобирается только
    // на этих двух правках — таскать рамку и крутить ползунки это не заставляет.
    LaunchedEffect(source, state.quarter, state.flipH) {
        ready = withContext(Dispatchers.IO) {
            if (state.quarter == 0 && !state.flipH) source else copyOriented(source, state)
        }
    }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF071426))
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCancel) {
                    Icon(Icons.Default.Close, stringResource(R.string.action_close), tint = Color.White)
                }
                Text(
                    stringResource(R.string.chat_photo_title),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                ApuTextAction(
                    label = stringResource(R.string.action_send),
                    enabled = !sending,
                    onClick = {
                        if (sending) return@ApuTextAction
                        sending = true
                        scope.launch {
                            val composed = withContext(Dispatchers.IO) {
                                runCatching {
                                    // Рендер идёт из исходного снимка: поворот и зеркало
                                    // применяет сам PhotoEdit, ровно один раз.
                                    val frame = PhotoEdit.render(source, state, ChatPhotoEncoder.adjustmentPaint(state.brightness, state.contrast, state.saturation))
                                    val bytes = ChatPhotoEncoder.encode(frame)
                                    frame.recycle()
                                    ComposedPhoto(bytes, caption.trim(), untouched = !state.isEdited)
                                }.getOrNull()
                            }
                            if (composed != null) onSend(composed) else sending = false
                        }
                    },
                    icon = Icons.Default.Send,
                )
            }

            val shown = ready
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (shown != null) {
                    PhotoEditSurface(
                        base = shown,
                        state = state,
                        onState = { state = it },
                    )
                }
            }

            PhotoEditTools(
                state = state,
                sourceWidth = shown?.width ?: source.width,
                sourceHeight = shown?.height ?: source.height,
                onState = { state = it },
            )

            Spacer(Modifier.height(6.dp))
            PhotoCaptionField(caption = caption, onCaption = { caption = it })
            PhotoSizeLine(source = source, state = state)
        }
    }
}

/** Повёрнутая и отражённая копия снимка для предпросмотра. */
private fun copyOriented(source: Bitmap, state: PhotoEdit.State): Bitmap {
    val matrix = android.graphics.Matrix().apply {
        postRotate(state.quarter * 90f)
        if (state.flipH) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        .let { if (it === source) it.copy(Bitmap.Config.ARGB_8888, false) else it }
}

/**
 * Снимок с рамкой обрезки: пальцами тянут уголки и двигают рамку целиком,
 * щипок по снимку не нужен — здесь обрезают, а не приближают.
 */
@Composable
private fun PhotoEditSurface(
    base: Bitmap,
    state: PhotoEdit.State,
    onState: (PhotoEdit.State) -> Unit,
) {
    val density = LocalDensity.current
    var surface by remember { mutableStateOf(IntSize.Zero) }
    val current by rememberUpdatedState(state)
    val currentSurface by rememberUpdatedState(surface)
    val handle = 28.dp
    val handlePx = with(density) { handle.toPx() }
    val goldEdge = with(density) { 1.5.dp.toPx() }
    val paint = remember(state.brightness, state.contrast, state.saturation) {
        ChatPhotoEncoder.adjustmentPaint(state.brightness, state.contrast, state.saturation)
    }

    // Прямоугольник, в который снимок вписан целиком.
    fun imageRect(area: IntSize): Rect {
        if (area.width <= 0 || area.height <= 0) return Rect.Zero
        val scale = minOf(area.width.toFloat() / base.width, area.height.toFloat() / base.height)
        val width = base.width * scale
        val height = base.height * scale
        val left = (area.width - width) / 2f
        val top = (area.height - height) / 2f
        return Rect(left, top, left + width, top + height)
    }

    val image = imageRect(surface)
    val cropLeft = image.left + state.crop.left * image.width
    val cropTop = image.top + state.crop.top * image.height
    val cropRight = image.left + state.crop.right * image.width
    val cropBottom = image.top + state.crop.bottom * image.height

    Box(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black)
            .onSizeChanged { surface = it },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val rect = imageRect(IntSize(size.width.toInt(), size.height.toInt()))
            val frame = current.crop
            val cropRect = Rect(
                rect.left + frame.left * rect.width,
                rect.top + frame.top * rect.height,
                rect.left + frame.right * rect.width,
                rect.top + frame.bottom * rect.height,
            )
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                // Весь снимок — приглушённо: видно, что именно отрезается.
                val dim = ChatPhotoEncoder.adjustmentPaint(current.brightness, current.contrast, current.saturation)
                dim.alpha = 90
                native.save()
                native.clipRect(rect.left, rect.top, rect.right, rect.bottom)
                native.drawBitmap(
                    base,
                    null,
                    android.graphics.RectF(rect.left, rect.top, rect.right, rect.bottom),
                    dim,
                )
                native.restore()
                // Внутри рамки — в полную силу и с выпрямлением: ровно так кадр
                // соберётся при отправке.
                native.save()
                native.clipRect(cropRect.left, cropRect.top, cropRect.right, cropRect.bottom)
                val scale = PhotoEdit.straightenScale(cropRect.width, cropRect.height, current.straighten)
                val centerX = (cropRect.left + cropRect.right) / 2f
                val centerY = (cropRect.top + cropRect.bottom) / 2f
                native.translate(centerX, centerY)
                native.rotate(-current.straighten)
                native.scale(scale, scale)
                native.translate(-centerX, -centerY)
                native.drawBitmap(
                    base,
                    null,
                    android.graphics.RectF(rect.left, rect.top, rect.right, rect.bottom),
                    paint,
                )
                native.restore()
            }
            // Затемнение вне рамки.
            val shade = Color.Black.copy(alpha = 0.55f)
            drawRect(shade, Offset(0f, 0f), Size(size.width, cropRect.top.coerceAtLeast(0f)))
            drawRect(
                shade,
                Offset(0f, cropRect.bottom),
                Size(size.width, (size.height - cropRect.bottom).coerceAtLeast(0f)),
            )
            drawRect(shade, Offset(0f, cropRect.top), Size(cropRect.left.coerceAtLeast(0f), cropRect.height))
            drawRect(
                shade,
                Offset(cropRect.right, cropRect.top),
                Size((size.width - cropRect.right).coerceAtLeast(0f), cropRect.height),
            )
            // Сетка третей внутри рамки.
            val grid = Color.White.copy(alpha = 0.22f)
            for (step in 1..2) {
                val x = cropRect.left + cropRect.width * step / 3f
                drawLine(grid, Offset(x, cropRect.top), Offset(x, cropRect.bottom), strokeWidth = 1f)
                val y = cropRect.top + cropRect.height * step / 3f
                drawLine(grid, Offset(cropRect.left, y), Offset(cropRect.right, y), strokeWidth = 1f)
            }
            drawRect(
                Color(0xFFD4AF37),
                Offset(cropRect.left, cropRect.top),
                Size(cropRect.width, cropRect.height),
                style = Stroke(goldEdge),
            )
        }
        // Рамку двигают целиком.
        Box(
            Modifier
                .offset { IntOffset(cropLeft.roundToInt(), cropTop.roundToInt()) }
                .size(
                    with(density) { (cropRight - cropLeft).coerceAtLeast(1f).toDp() },
                    with(density) { (cropBottom - cropTop).coerceAtLeast(1f).toDp() },
                )
                .pointerInput(base) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        val area = imageRect(currentSurface)
                        if (area.width <= 0f || area.height <= 0f) return@detectDragGestures
                        onState(PhotoEdit.moveCrop(current, drag.x / area.width, drag.y / area.height))
                    }
                },
        )
        // Уголки тянут саму рамку.
        val corners = listOf(
            cropLeft to cropTop,
            cropRight to cropTop,
            cropRight to cropBottom,
            cropLeft to cropBottom,
        )
        corners.forEachIndexed { index, (x, y) ->
            Box(
                Modifier
                    .offset { IntOffset((x - handlePx / 2f).roundToInt(), (y - handlePx / 2f).roundToInt()) }
                    .size(handle)
                    .pointerInput(index, base) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            val area = imageRect(currentSurface)
                            if (area.width <= 0f || area.height <= 0f) return@detectDragGestures
                            onState(
                                PhotoEdit.withCorner(current, index, drag.x / area.width, drag.y / area.height),
                            )
                        }
                    },
            ) {
                Box(Modifier.fillMaxSize().clip(CircleShape).border(2.dp, ApuGold, CircleShape))
            }
        }
    }
}

/** Инструменты: пропорции, поворот, зеркало, сброс и четыре регулятора. */
@Composable
private fun PhotoEditTools(
    state: PhotoEdit.State,
    sourceWidth: Int,
    sourceHeight: Int,
    onState: (PhotoEdit.State) -> Unit,
) {
    var adjustment by remember { mutableStateOf(Adjustment.STRAIGHTEN) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PhotoEdit.ASPECTS.forEach { id ->
                ApuPremiumChip(
                    label = if (id == "original") stringResource(R.string.chat_photo_aspect_original) else id,
                    selected = false,
                    onClick = { onState(PhotoEdit.withAspect(state, id, sourceWidth, sourceHeight)) },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApuPremiumButton(
                label = stringResource(R.string.chat_photo_rotate),
                onClick = { onState(PhotoEdit.rotateQuarter(state)) },
                icon = Icons.Default.RotateRight,
                compact = true,
            )
            ApuPremiumButton(
                label = stringResource(R.string.chat_photo_mirror),
                onClick = { onState(PhotoEdit.toggleFlip(state)) },
                icon = Icons.Default.SwapHoriz,
                compact = true,
            )
            ApuPremiumButton(
                label = stringResource(R.string.chat_photo_reset),
                onClick = { onState(PhotoEdit.State()) },
                icon = Icons.Default.Refresh,
                compact = true,
                enabled = state.isEdited,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Adjustment.entries.forEach { item ->
                ApuPremiumChip(
                    label = stringResource(item.label),
                    selected = adjustment == item,
                    onClick = { adjustment = item },
                )
            }
        }
        val value = adjustment.value(state)
        Text(
            stringResource(adjustment.label) + ": " + value.roundToInt(),
            color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.labelMedium,
        )
        ApuPremiumSlider(
            value = value,
            onValueChange = { onState(adjustment.apply(state, it)) },
            valueRange = adjustment.range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Четыре регулятора правки: угол, свет, контраст, насыщенность. */
private enum class Adjustment(val label: Int, val range: ClosedFloatingPointRange<Float>) {
    STRAIGHTEN(R.string.chat_photo_straighten, -PhotoEdit.STRAIGHTEN_LIMIT..PhotoEdit.STRAIGHTEN_LIMIT),
    BRIGHTNESS(R.string.chat_photo_brightness, -100f..100f),
    CONTRAST(R.string.chat_photo_contrast, -100f..100f),
    SATURATION(R.string.chat_photo_saturation, -100f..100f);

    fun value(state: PhotoEdit.State): Float = when (this) {
        STRAIGHTEN -> state.straighten
        BRIGHTNESS -> state.brightness.toFloat()
        CONTRAST -> state.contrast.toFloat()
        SATURATION -> state.saturation.toFloat()
    }

    fun apply(state: PhotoEdit.State, newValue: Float): PhotoEdit.State = when (this) {
        STRAIGHTEN -> PhotoEdit.withStraighten(state, newValue)
        BRIGHTNESS -> state.copy(brightness = newValue.roundToInt())
        CONTRAST -> state.copy(contrast = newValue.roundToInt())
        SATURATION -> state.copy(saturation = newValue.roundToInt())
    }
}

/** Поле подписи под фото. */
@Composable
private fun PhotoCaptionField(caption: String, onCaption: (String) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFFF9FAFC))
            .border(1.dp, ApuGold.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (caption.isEmpty()) {
                    Text(
                        stringResource(R.string.chat_photo_caption_hint),
                        color = ApuBubbleMutedColor,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                BasicTextField(
                    value = caption,
                    onValueChange = { onCaption(it.take(PhotoCaption.MAX_CAPTION_CHARS)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = ApuBubbleTextColor),
                    cursorBrush = SolidColor(ApuBubbleAccentColor),
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (caption.isNotEmpty()) {
                Text(
                    PhotoCaption.remainingChars(caption).toString(),
                    color = ApuBubbleMutedColor,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

/**
 * Настоящий размер файла после сжатия — считается по тому же кадру, который
 * уедет собеседнику, и потому совпадает с тем, что придёт.
 */
@Composable
private fun PhotoSizeLine(source: Bitmap, state: PhotoEdit.State) {
    var size by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(source, state) {
        delay(400)
        size = withContext(Dispatchers.IO) {
            runCatching {
                val frame = PhotoEdit.render(
                    source.copy(Bitmap.Config.ARGB_8888, false),
                    state,
                    ChatPhotoEncoder.adjustmentPaint(state.brightness, state.contrast, state.saturation),
                )
                val bytes = ChatPhotoEncoder.encode(frame)
                frame.recycle()
                bytes.size
            }.getOrNull()
        }
    }
    Text(
        text = when (val bytes = size) {
            null -> stringResource(R.string.chat_photo_size_counting)
            else -> stringResource(R.string.chat_photo_size, FileTransferRouter.formatSize(bytes.toLong()))
        },
        color = Color.White.copy(alpha = 0.7f),
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
