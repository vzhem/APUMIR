package com.vladimir.messenger.data.link

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.media.ExifInterface
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Задача 82 (2026-12-31): ссылка «встроена в картинку».
 *
 * Общая копия неподвижной картинки (jpeg/png) получает сверху плашку:
 * «Переслано из APU» и короткая ссылка на источник. Плашка переживает
 * перекодирование чужими мессенджерами, поэтому ссылка доезжает до
 * получателя, даже если подпись к сообщению где-то отрезали. Оригинал
 * не трогается: штампуется только файл в cache/shared.
 *
 * Анимация (gif/webp) и прочие типы не штампуются: возврат null означает
 * «отправлять как есть» (подпись в EXTRA_TEXT при этом всё равно ставится).
 */
object ShareImageStamp {

    private const val TAG = "ShareImageStamp"
    private const val MAX_DIM = 3000

    /** Штампованная копия или null, если штамповать нельзя/не вышло. */
    suspend fun stamp(context: Context, src: File, mediaType: String, caption: String): File? =
        withContext(Dispatchers.IO) {
            runCatching { stampInternal(context, src, mediaType, caption) }
                .onFailure { Log.w(TAG, "stamp failed: ${it.javaClass.simpleName}") }
                .getOrNull()
        }

    private fun stampInternal(context: Context, src: File, mediaType: String, caption: String): File? {
        val mt = mediaType.substringBefore(';').trim().lowercase()
        if (mt != "image/jpeg" && mt != "image/png") return null
        val lines = caption.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(2)
        if (lines.isEmpty() || !src.isFile) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_DIM) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(src.path, opts) ?: return null
        val bmp = applyExifRotation(decoded, src)
        val work = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
        if (work !== bmp) bmp.recycle()

        val pad = (work.width * 0.03f).coerceIn(10f, 48f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        val fitted = lines.map { line ->
            var size = (minOf(work.width, work.height) * 0.052f).coerceIn(13f, 64f)
            paint.textSize = size
            while (size > 9f && paint.measureText(line) > work.width - pad * 2) {
                size -= 2f
                paint.textSize = size
            }
            line to size
        }
        val lineStep = fitted.maxOf { it.second } * 1.35f
        val bandH = (lineStep * fitted.size + pad).toInt().coerceAtLeast(1)
        val canvas = Canvas(work)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(190, 0, 0, 0)
        canvas.drawRect(0f, 0f, work.width.toFloat(), bandH.toFloat(), paint)
        paint.color = Color.WHITE
        var y = pad * 0.7f + fitted[0].second
        for ((line, size) in fitted) {
            paint.textSize = size
            canvas.drawText(line, pad, y, paint)
            y += lineStep
        }

        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val base = src.name.substringBeforeLast('.', src.name).ifBlank { "image" }
        val out = File(dir, base + "_apu.jpg")
        FileOutputStream(out).use { work.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        work.recycle()
        return out.takeIf { it.isFile && it.length() > 0 }
    }

    /** Повернуть по EXIF, чтобы штампованная копия не легла боком у получателя. */
    private fun applyExifRotation(bmp: Bitmap, src: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bmp
        }
        return runCatching { Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true) }
            .getOrDefault(bmp)
    }
}
