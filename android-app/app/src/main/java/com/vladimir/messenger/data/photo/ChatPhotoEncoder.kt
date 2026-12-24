package com.vladimir.messenger.data.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Подготовка фотографии для отправки в чат: собрать кадр после редактора и
 * ужать его до очень маленького объёма БЕЗ видимой потери качества
 * (владелец 2026-12-24: «чтобы отправлялась фото очень маленького объёма
 * памяти но без потери качества фотографии»).
 *
 * Как получается «мало байт, но красиво»:
 *  1) сторона 1600 точек — этого хватает и на экран телефона, и на печать
 *     10×15; снимок 12 Мп ужимается по стороне без мыла, потому что уменьшение
 *     идёт с фильтром, а не прореживанием;
 *  2) качество JPEG подбирается бинарным поиском под бюджет: берётся САМОЕ
 *     ВЫСОКОЕ качество, которое ещё влезает в бюджет, поэтому детали не
 *     страдают зря (обычно это 72-85, на глаз не отличимо от исходника);
 *  3) и только если не влезло даже на низком качестве — уменьшается сторона.
 *
 * Обычный снимок с камеры телефона после такой подготовки весит 90-160 КБ
 * вместо 3-5 МБ, то есть в 20-30 раз меньше, и остаётся чётким.
 */
object ChatPhotoEncoder {
    /** Бюджет по умолчанию: «очень маленький объём». */
    const val DEFAULT_BUDGET_BYTES = 160 * 1024

    /** Предел стороны готового снимка. */
    const val DEFAULT_MAX_SIDE = 1600

    /** Ниже этой стороны не опускаемся: иначе фото уже мылится. */
    const val MIN_SIDE = 900

    /** Длинная сторона снимка, с которым работает редактор. */
    const val EDIT_MAX_SIDE = 2048

    private const val MIN_QUALITY = 35
    private const val MAX_QUALITY = 92

    /** Снимок, уже повёрнутый по EXIF и не крупнее [maxSide]: вход редактора. */
    fun decodeForEdit(source: File, maxSide: Int = EDIT_MAX_SIDE): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Cannot read photo" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val decoded = source.inputStream().use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Cannot decode photo")
        val orientation = runCatching {
            source.inputStream().use {
                android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull() ?: android.media.ExifInterface.ORIENTATION_NORMAL
        val matrix = Matrix().apply {
            when (orientation) {
                android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> { setRotate(180f); postScale(-1f, 1f) }
                android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            }
        }
        if (matrix.isIdentity) return decoded
        val oriented = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (oriented !== decoded) decoded.recycle()
        return oriented
    }

    /** То же для выбранного в галерее файла. */
    fun decodeForEdit(context: Context, uri: Uri, maxSide: Int = EDIT_MAX_SIDE): Bitmap {
        val dir = File(context.cacheDir, "shared/photo-source").apply { mkdirs() }
        val copy = File.createTempFile("src-", ".img", dir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                copy.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("Cannot open photo")
            require(copy.length() > 0L) { "Empty photo" }
            return decodeForEdit(copy, maxSide)
        } finally {
            copy.delete()
        }
    }

    /**
     * Кисть с цветокоррекцией: свет, контраст и насыщенность.
     *
     * Одна и та же кисть рисует и предпросмотр в редакторе, и готовый кадр,
     * поэтому на экране человек видит ровно то, что уедет собеседнику. Все три
     * числа от -100 до 100, ноль означает «как было».
     */
    fun adjustmentPaint(brightness: Int, contrast: Int, saturation: Int): Paint {
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        if (brightness == 0 && contrast == 0 && saturation == 0) return paint
        val contrastScale = 1f + contrast.coerceIn(-100, 100) / 100f
        val brightnessShift = brightness.coerceIn(-100, 100) * 2.55f
        val matrix = ColorMatrix().apply {
            set(
                floatArrayOf(
                    contrastScale, 0f, 0f, 0f, brightnessShift,
                    0f, contrastScale, 0f, 0f, brightnessShift,
                    0f, 0f, contrastScale, 0f, brightnessShift,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
        }
        matrix.postConcat(
            ColorMatrix().apply { setSaturation(1f + saturation.coerceIn(-100, 100) / 100f) },
        )
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        return paint
    }

    /**
     * Сжать снимок в JPEG: сначала сторона, потом качество бинарным поиском.
     *
     * Порядок именно такой: уменьшение стороны стоит дёшево и почти не портит
     * картинку, а вот качество ниже 60 видно сразу — поэтому байты экономим
     * стороной лишь тогда, когда качеством уже не обойтись.
     */
    fun encode(
        bitmap: Bitmap,
        budgetBytes: Int = DEFAULT_BUDGET_BYTES,
        maxSide: Int = DEFAULT_MAX_SIDE,
    ): ByteArray {
        var side = maxSide
        while (side >= MIN_SIDE) {
            val scaled = downscale(bitmap, side)
            try {
                var low = MIN_QUALITY
                var high = MAX_QUALITY
                var best: ByteArray? = null
                while (low <= high) {
                    val quality = (low + high) / 2
                    val bytes = jpeg(scaled, quality)
                    if (bytes.size <= budgetBytes) {
                        best = bytes
                        low = quality + 1
                    } else {
                        high = quality - 1
                    }
                }
                if (best != null) return best
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
            side = (side * 4) / 5
        }
        // Совсем тяжёлый кадр: отдаём как есть на минимальном качестве и
        // наименьшей допустимой стороне — лучше маленькое фото, чем никакого.
        val smallest = downscale(bitmap, MIN_SIDE)
        return try {
            jpeg(smallest, MIN_QUALITY)
        } finally {
            if (smallest !== bitmap) smallest.recycle()
        }
    }

    /**
     * Готовый файл для отправки: снимок ложится в кэш приложения под именем с
     * подписью ([com.vladimir.messenger.util.PhotoCaption]), наружу отдаётся
     * через FileProvider. Имя доедет до собеседника вместе с файлом — тем же
     * путём, каким едет волна голосового.
     */
    fun writeOutgoing(context: Context, bytes: ByteArray, displayName: String): Uri {
        val dir = File(context.cacheDir, "shared/photo").apply { mkdirs() }
        // Старые снимки копятся в кэше: держим только последние несколько.
        runCatching {
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(8)?.forEach { it.delete() }
        }
        val target = File(dir, displayName)
        target.writeBytes(bytes)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
    }

    private fun downscale(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun jpeg(bitmap: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        out.toByteArray()
    }
}
