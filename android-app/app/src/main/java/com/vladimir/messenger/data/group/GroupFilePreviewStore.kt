package com.vladimir.messenger.data.group

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Миниатюры фото файловых карточек сообществ.
 *
 * Полные копии файлов живут по сроку передачи (у тяжёлого — сутки, у
 * остального — неделя): потом карточка автора у себя же показывала имя
 * файла вместо картинки (владелец, 2026-12-27: «перестало показывать
 * фотографии»). Миниатюра ≤640px JPEG переживает уборку копий: карточка
 * рисует её, а полный файл ходит за байтами по-старому — «Скачать» у
 * получателя и раздача у автора уборкой миниатюр не затрагиваются.
 * Хранилище ограничено сверху: самые старые миниатюры вытесняются.
 */
class GroupFilePreviewStore(private val root: File) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduled = mutableSetOf<String>()

    fun file(sha256: String): File? =
        if (isSha256(sha256)) File(root, "$sha256.jpg").takeIf { it.isFile } else null

    /** Ручное удаление из медиатеки владельца. */
    fun delete(sha256: String): Boolean =
        isSha256(sha256) && File(root, "$sha256.jpg").delete()

    /**
     * Готовая миниатюра — сразу; нет — запланировать генерацию из [source]
     * (один раз на хэш, фоном). Возвращает null, пока миниатюры нет:
     * вызывающий (отрисовка карточки) повторит запрос при следующей
     * перерисовке, файл к тому времени будет готов.
     */
    fun thumbOrSchedule(sha256: String, source: File?): File? {
        file(sha256)?.let { return it }
        val src = source?.takeIf { it.isFile } ?: return null
        val already = synchronized(scheduled) { !scheduled.add(sha256) }
        if (!already) {
            scope.launch {
                try {
                    generateNow(sha256, src)
                } catch (e: Exception) {
                    Log.w(TAG, "group preview thumbnail scheduling failed", e)
                } finally {
                    synchronized(scheduled) { scheduled.remove(sha256) }
                }
            }
        }
        return null
    }

    /**
     * Сгенерировать миниатюру из полного файла. Синхронно (вызывающий —
     * уже на IO). null, если декодировать не удалось; битый файл на месте
     * готовой миниатюры никогда не появляется (атомарный переезд).
     */
    fun generateNow(sha256: String, source: File): File? {
        if (!isSha256(sha256) || !source.isFile) return null
        val target = File(root, "$sha256.jpg")
        if (target.isFile) return target
        return try {
            val bitmap = decodeDownscaled(source) ?: return null
            root.mkdirs()
            val temporary = File(root, ".$sha256.${UUID.randomUUID()}.tmp")
            try {
                FileOutputStream(temporary).use { output ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 74, output)
                    output.flush()
                    output.fd.sync()
                }
                Files.move(
                    temporary.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (error: Exception) {
                temporary.delete()
                throw error
            } finally {
                bitmap.recycle()
            }
            target.setLastModified(System.currentTimeMillis())
            pruneOldest()
            target
        } catch (e: Exception) {
            Log.w(TAG, "group preview thumbnail generation failed", e)
            null
        }
    }

    private fun decodeDownscaled(source: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_SIDE_PX &&
            bounds.outHeight / (sample * 2) >= MAX_SIDE_PX
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(source.absolutePath, options) ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= MAX_SIDE_PX) return decoded
        val scale = MAX_SIDE_PX.toFloat() / longest.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /** Потолок хранилища миниатюр: убираем самые старые. */
    private fun pruneOldest() {
        val files = root.listFiles()?.filter {
            it.isFile && it.name.endsWith(".jpg") && isSha256(it.nameWithoutExtension)
        } ?: return
        val excess = files.size - MAX_THUMBNAILS
        if (excess <= 0) return
        files.sortedBy { it.lastModified() }.take(excess).forEach { it.delete() }
    }

    private companion object {
        const val TAG = "GroupPreviewStore"
        const val MAX_SIDE_PX = 640
        const val MAX_THUMBNAILS = 2048

        fun isSha256(value: String): Boolean =
            value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

        /**
         * Задача 75: готовая миниатюра по хэшу без доступа к живому стору —
         * чип staged-вложения в UI показывает фото до отправки. Корень тот
         * же, что у GroupFileSwarm.previewStore.
         */
        fun previewFile(context: Context, sha256: String): File? =
            if (isSha256(sha256)) {
                File(File(context.noBackupFilesDir, "group_file_preview/v1"), "$sha256.jpg")
                    .takeIf { it.isFile }
            } else {
                null
            }
    }
}
