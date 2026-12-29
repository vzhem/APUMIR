package com.vladimir.messenger.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Сжатие аватара для передачи по сети.
 *
 * Раньше: фиксированные 96x96 и качество 70 (комментарий «маленький JPEG»).
 * Профиль показывает аватар на 88 dp, а полноэкранный просмотр — во весь
 * экран: 96 пикселей растягивались в мыло (владелец, 2026-12-26).
 *
 * Теперь — тот же приём, что в [InlineImage.encodeWithinLimit] и
 * ChatPhotoEncoder: сторона начинается с [MAX_SIDE], качество подбирается
 * бинарным поиском под бюджет символов; сторона уменьшается только если
 * приличного качества не вышло. Бюджет [MAX_B64_CHARS] выбран под самый
 * строгий потребитель: relay-конверт ядра 64 КБ целиком
 * (`MAX_MESH_RELAY_ENVELOPE_BYTES`) — кадр аватара должен пролезать туда
 * даже при передаче не напрямую, а через хранителей. Приёмники принимают
 * до 64_000 символов (GroupRepository/GroupAvatarReplication).
 */
object AvatarCompress {

    const val MAX_B64_CHARS = 58_000
    const val MAX_SIDE = 512
    private const val MIN_SIDE = 256
    private const val MIN_QUALITY = 45
    private const val GOOD_ENOUGH_QUALITY = 60

    // Декодируем не крупнее этого: финальный аватар всё равно ≤512, а
    // полноразмерный снимок с камеры — десятки мегабайт в памяти.
    private const val DECODE_MAX_SIDE = 1080

    fun compressUri(context: Context, uri: String, size: Int = MAX_SIDE, quality: Int = 92): String? {
        return try {
            val bmp = decodeUpright(context, Uri.parse(uri)) ?: return null

            val square = cropToSquare(bmp)
            val encoded = encodeWithinLimit(square, size.coerceIn(MIN_SIDE, MAX_SIDE), quality)
            if (square !== bmp) square.recycle()
            if (bmp !== square) bmp.recycle()
            encoded
        } catch (e: Exception) {
            null
        }
    }

    /** Качество бинарным поиском под [MAX_B64_CHARS]; сторона вниз — только если качество вышло ниже [GOOD_ENOUGH_QUALITY]. */
    private fun encodeWithinLimit(source: Bitmap, startSide: Int, maxQuality: Int): String? {
        var side = startSide
        var fallback: String? = null
        while (side >= MIN_SIDE) {
            val scaled = if (source.width == side) {
                source
            } else {
                Bitmap.createScaledBitmap(source, side, side, true)
            }
            try {
                var low = MIN_QUALITY
                var high = maxQuality.coerceIn(MIN_QUALITY, 100)
                var best: String? = null
                var bestQuality = 0
                while (low <= high) {
                    val trial = (low + high) / 2
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, trial, out)
                    val encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    if (encoded.length <= MAX_B64_CHARS) {
                        best = encoded
                        bestQuality = trial
                        low = trial + 1
                    } else {
                        high = trial - 1
                    }
                }
                if (best != null) {
                    if (bestQuality >= GOOD_ENOUGH_QUALITY) return best
                    fallback = best
                }
            } finally {
                if (scaled !== source) scaled.recycle()
            }
            side = (side * 3) / 4
        }
        // Патологическая шумная картинка может не влезть ни в один бюджет —
        // отдаём наименьший вариант: потерять аватар целиком хуже, чем
        // картинка чуть крупнее бюджета (приёмники режут на 64_000).
        return fallback
    }

    /** Декодировать ограничением размера и EXIF-поворотом (галерея отдаёт снимок боком). */
    private fun decodeUpright(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / sample > DECODE_MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

        val degrees = context.contentResolver.openInputStream(uri)?.use { stream ->
            when (ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        if (degrees == 0f) return bitmap
        val rotated = Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height,
            Matrix().apply { postRotate(degrees) },
            true,
        )
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    /**
     * Вырезать центральный квадрат.
     *
     * Раньше картинка любых пропорций ВТИСКИВАЛАСЬ в квадрат
     * (`createScaledBitmap` тянет по обеим сторонам независимо). Широкий снимок
     * сплющивался по горизонтали и вытягивался по вертикали, а в круглой рамке
     * это выглядело как чёрные полосы сверху и снизу и сжатое лицо.
     *
     * Берём наибольший квадрат из середины: пропорции сохраняются, обрезаются
     * только края - именно так ведут себя аватары в других мессенджерах.
     */
    private fun cropToSquare(source: Bitmap): Bitmap {
        val side = min(source.width, source.height)
        if (side <= 0 || (source.width == source.height)) return source
        // Центрируем: у портрета срезаем верх и низ поровну, у панорамы - бока.
        val left = max(0, (source.width - side) / 2)
        val top = max(0, (source.height - side) / 2)
        return Bitmap.createBitmap(source, left, top, side, side)
    }
}
