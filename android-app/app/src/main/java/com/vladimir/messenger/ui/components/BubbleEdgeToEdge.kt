package com.vladimir.messenger.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.aspectRatio
import java.io.File

/**
 * Lets media extend through a bubble's horizontal content padding while keeping
 * the surrounding text inset. The bubble surface remains responsible for
 * clipping the media to its own rounded outline.
 */
fun Modifier.edgeToEdgeInBubble(horizontalInset: Dp): Modifier = layout { measurable, constraints ->
    val insetPx = horizontalInset.roundToPx().coerceAtLeast(0)
    val extraPx = insetPx * 2
    val maxWidth = if (constraints.hasBoundedWidth) {
        (constraints.maxWidth + extraPx).coerceAtMost(Int.MAX_VALUE - 1)
    } else {
        constraints.maxWidth
    }
    val minWidth = (constraints.minWidth + extraPx).coerceAtMost(maxWidth)
    val placeable = measurable.measure(
        constraints.copy(minWidth = minWidth, maxWidth = maxWidth),
    )
    val width = (placeable.width - extraPx)
        .coerceAtLeast(constraints.minWidth)
        .coerceAtMost(constraints.maxWidth)
    layout(width, placeable.height) {
        placeable.place(-insetPx, 0)
    }
}

/**
 * Задача 77: размер фото в пузыре по-телеграмски — ящик на всю ширину
 * пузыря, высота по пропорциям снимка: фото большое и видно целиком,
 * без обрезки (задача 76) и без маленькой картинки посреди пузыря.
 * Пропорции зажаты в 0.5..2.4: экстремально высокие или широкие кадры
 * вписываются целиком с небольшими полями цвета пузыря.
 */
fun Modifier.photoBubbleSize(aspect: Float): Modifier =
    aspectRatio(aspect.coerceIn(0.5f, 2.4f))

/** То же по готовому битмапу снимка. */
fun Modifier.photoBubbleSize(bitmap: Bitmap): Modifier =
    photoBubbleSize(bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat())

/** Пропорции кадра по заголовку файла, без декодирования пикселей (для анимированных). */
fun fileAspectRatio(file: File): Float {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, options)
    val w = options.outWidth
    val h = options.outHeight
    return if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 1f
}
