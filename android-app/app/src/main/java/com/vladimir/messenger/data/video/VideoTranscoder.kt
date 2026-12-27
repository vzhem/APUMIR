package com.vladimir.messenger.data.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import java.util.concurrent.TimeUnit
import androidx.core.content.FileProvider
import java.io.File

/**
 * Перекодирование видео перед отправкой: как фото пережимаются
 * `ChatPhotoEncoder`, только пресетами [VideoQuality]. Владелец 2026-12-27
 * попросил «сжимать объём, но чтобы качество оставалось высокое» —
 * поэтому пресет по умолчанию [VideoQuality.HIGH], а если исходник и так
 * укладывается в пресет, файл уходит самого оригинала ради, без перекодирования.
 *
 * Схема: декодер → поверхность энкодера AVC → муксер MP4. Звуковая
 * дорожка копируется пакетами из исходника без пережимания (вторая
 * копия экстрактора на тот же источник). Поворот кадра — подсказка
 * муксеру (`setOrientationHint`), пиксели не крутим.
 *
 * Любой сбой возвращает null, и вызывающий отправляет исходный файл:
 * сжатие — улучшение, а не условие отправки. Никогда не бросает наружу.
 */
object VideoTranscoder {
    private const val TAG = "VideoTranscoder"
    private const val MIME_AVC = "video/avc"

    /** Визитка исходника для decisions «надо ли пережимать». */
    internal data class Probe(
        val width: Int,
        val height: Int,
        val rotation: Int,
        val durationMs: Long,
        val sizeBytes: Long,
        val frameRate: Int,
    ) {
        /** Оценка битрейта всего файла (видео+звук), бит/с; 0, если данных нет. */
        val estimatedBitrateBps: Long
            get() = if (durationMs > 0 && sizeBytes > 0) sizeBytes * 8 * 1000 / durationMs else 0L
    }

    /** Нужно ли перекодирование под [quality]: рескейл или битрейт выше пресета. */
    internal fun needsTranscode(probe: Probe, quality: VideoQuality): Boolean {
        if (quality == VideoQuality.ORIGINAL) return false
        val longSide = maxOf(probe.width, probe.height)
        if (longSide > quality.maxLongSide) return true
        // 15% допуск: хвост битрейта часто сидит в звуке и служебных полях.
        return probe.estimatedBitrateBps > quality.bitrateBps * 115 / 100
    }

    /** Целевые размеры кадра: пропорции сохраняем, стороны чётные (требование AVC). */
    internal fun targetSize(probe: Probe, quality: VideoQuality): Pair<Int, Int> {
        val longSide = maxOf(probe.width, probe.height).coerceAtLeast(1)
        val scale = minOf(1f, quality.maxLongSide.toFloat() / longSide)
        fun even(v: Float): Int = ((v / 2f).toInt() * 2).coerceAtLeast(2)
        return even(probe.width * scale) to even(probe.height * scale)
    }

    /** Оценка размера после [quality] для подписи в пикере; null, если оценить нечего. */
    fun estimateBytes(sizeBytes: Long, durationMs: Long, quality: VideoQuality): Long? {
        if (quality == VideoQuality.ORIGINAL || sizeBytes <= 0 || durationMs <= 0) return null
        val videoBytes = quality.bitrateBps.toLong() * durationMs / 8_000
        // Звук и контейнер не пережимаем: даём им запас до реальных 15%.
        val estimated = videoBytes * 115 / 100
        return minOf(sizeBytes, estimated)
    }

    private fun probe(context: Context, uri: Uri): Probe? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            if (width <= 0 || height <= 0) return null
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toIntOrNull() ?: 30
            val size = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull()?.takeIf { it > 0 } ?: sizeFromQuery(context, uri)
            return Probe(width, height, rotation, duration, size, fps.coerceIn(1, 60))
        } catch (e: Exception) {
            Log.w(TAG, "video probe failed", e)
            return null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun sizeFromQuery(context: Context, uri: Uri): Long {
        val size = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { if (it.moveToFirst()) it.getLong(0) else -1L }
        }.getOrNull() ?: -1L
        return size.takeIf { it > 0 } ?: 0L
    }

    private fun displayName(context: Context, uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull().orBlankIfEmpty()
        return name ?: "video"
    }

    private fun String?.orBlankIfEmpty(): String? = this?.takeIf { it.isNotBlank() }

    /**
     * Перекодировать [source] под [quality] во временный файл приложения.
     * Возвращает null, если перекодирование не нужно (оригинал уже в пресете)
     * или не получилось, — тогда вызывающий отправляет исходник.
     */
    fun transcodeToCache(context: Context, source: Uri, quality: VideoQuality): Uri? {
        val appContext = context.applicationContext
        val info = probe(appContext, source) ?: return null
        if (!needsTranscode(info, quality)) return null
        val (targetW, targetH) = targetSize(info, quality)
        val dir = File(appContext.cacheDir, "shared/video").apply { mkdirs() }
        pruneOld(dir)
        val outFile = uniqueTarget(dir, displayName(appContext, source))
        return try {
            transcode(appContext, source, info, quality, targetW, targetH, outFile)
            if (outFile.isFile && outFile.length() > 0) {
                FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", outFile)
            } else {
                Log.w(TAG, "transcode produced no file")
                outFile.delete()
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "video transcode failed, sending original", e)
            runCatching { outFile.delete() }
            null
        }
    }

    private fun pruneOld(dir: File) {
        runCatching {
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
        }
    }

    private fun uniqueTarget(dir: File, sourceName: String): File {
        val base = sourceName.substringBeforeLast('.', sourceName)
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .ifBlank { "video" }
        var candidate = File(dir, "$base.mp4")
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_${counter}.mp4")
            counter++
        }
        return candidate
    }

    private fun transcode(
        context: Context,
        source: Uri,
        info: Probe,
        quality: VideoQuality,
        targetW: Int,
        targetH: Int,
        outFile: File,
    ) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(context, source, null)
            audioExtractor.setDataSource(context, source, null)
            val videoTrack = (0 until videoExtractor.trackCount).firstOrNull { index ->
                videoExtractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("no video track")
            val audioTrack = (0 until audioExtractor.trackCount).firstOrNull { index ->
                audioExtractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            val sourceFormat = videoExtractor.getTrackFormat(videoTrack)
            val videoMime = sourceFormat.getString(MediaFormat.KEY_MIME) ?: error("video mime missing")

            val fpsCap = when (quality) {
                VideoQuality.ECONOMY -> 30
                else -> 60
            }
            val encoderFormat = MediaFormat.createVideoFormat(MIME_AVC, targetW, targetH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, quality.bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, minOf(info.frameRate, fpsCap).coerceAtLeast(1))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                if (Build.VERSION.SDK_INT >= 23) {
                    setInteger(
                        MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR,
                    )
                }
            }

            val mux = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            if (info.rotation != 0) {
                runCatching { mux.setOrientationHint(info.rotation) }
            }
            var audioMuxTrack = -1
            var audioDurationUs = Long.MAX_VALUE
            // Муксер можно стартовать, когда судьба звука решена (встал или нет):
            // иначе неудавшийся addTrack звука навсегда заблокировал бы видео.
            var audioSettled = audioTrack == null
            if (audioTrack != null) {
                try {
                    val audioFormat = audioExtractor.getTrackFormat(audioTrack)
                    audioMuxTrack = mux.addTrack(audioFormat)
                    audioSettled = true
                    audioDurationUs = run {
                        val us = audioFormat.getLong(MediaFormat.KEY_DURATION, -1L)
                        if (us > 0) us else Long.MAX_VALUE
                    }
                    audioExtractor.selectTrack(audioTrack)
                } catch (e: Exception) {
                    // Звук не встал в контейнер — едем без него, а не падаем целиком.
                    Log.w(TAG, "audio track copy unavailable", e)
                    audioMuxTrack = -1
                    audioSettled = true
                }
            }

            val enc = MediaCodec.createEncoderByType(MIME_AVC)
            encoder = enc
            enc.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = enc.createInputSurface()
            enc.start()

            val dec = MediaCodec.createDecoderByType(videoMime)
            decoder = dec
            dec.configure(sourceFormat, inputSurface, null, 0)
            dec.start()

            videoExtractor.selectTrack(videoTrack)

            var videoMuxTrack = -1
            var muxStarted = false
            fun maybeStartMuxer() {
                if (!muxStarted && videoMuxTrack >= 0 && audioSettled) {
                    mux.start()
                    muxStarted = true
                }
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var decoderEos = false
            var decoderDone = false
            var encoderEosSignaled = false
            var encoderDone = false
            var firstVideoPts = -1L
            var lastVideoPts = -1L
            var firstAudioPts = -1L
            var emptyDrainsAfterEos = 0
            val audioBuffer = java.nio.ByteBuffer.allocate(256 * 1024)
            val audioInfo = MediaCodec.BufferInfo()
            var audioEos = audioMuxTrack < 0

            fun copyAudioDue(upToPtsUs: Long) {
                if (audioEos || !muxStarted) return
                while (true) {
                    val sampleSize = audioExtractor.readSampleData(audioBuffer, 0)
                    if (sampleSize < 0) {
                        audioEos = true
                        return
                    }
                    val pts = audioExtractor.sampleTime
                    // Копируем только то, что не убежало впереди видео: порядок
                    // пакетов в контейнере должен идти по таймлайну.
                    if (pts > upToPtsUs && upToPtsUs >= 0) {
                        // Пакет ещё не созрел: readSampleData не продвинул экстрактор
                        // без advance(), так что следующий вызов прочитает его снова.
                        return
                    }
                    if (firstAudioPts < 0) firstAudioPts = pts
                    audioInfo.set(0, sampleSize, maxOf(0L, pts - firstAudioPts), 0)
                    try {
                        mux.writeSampleData(audioMuxTrack, audioBuffer, audioInfo)
                    } catch (e: Exception) {
                        Log.w(TAG, "audio sample write failed, dropping audio", e)
                        audioEos = true
                        return
                    }
                    audioExtractor.advance()
                    if (pts >= audioDurationUs) {
                        audioEos = true
                        return
                    }
                }
            }

            val startedAtNs = System.nanoTime()
            while (!encoderDone) {
                // Страховка от зависшего декодера на битом файле: 15 минут — дольше любого честного перекодирования.
                if (System.nanoTime() - startedAtNs > TimeUnit.MINUTES.toNanos(15)) {
                    error("video transcode timed out")
                }
                // 1) Кормим декодер.
                if (!decoderEos) {
                    val inputIndex = dec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = dec.getInputBuffer(inputIndex)!!
                        val sampleSize = videoExtractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            dec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            decoderEos = true
                        } else {
                            dec.queueInputBuffer(inputIndex, 0, sampleSize, videoExtractor.sampleTime, 0)
                            videoExtractor.advance()
                        }
                    }
                }
                // 2) Кадры декодера уходят сразу на поверхность энкодера.
                if (decoderDone) {
                    // выход декодера уже завершён; ниже только дренируем энкодер
                } else {
                    var outIndex = dec.dequeueOutputBuffer(bufferInfo, 0)
                    while (outIndex >= 0) {
                        val isEos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        dec.releaseOutputBuffer(outIndex, true)
                        if (isEos) decoderDone = true
                        outIndex = dec.dequeueOutputBuffer(bufferInfo, 0)
                    }
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !decoderDone) {
                        // поверхность на выходе: формат нам не нужен
                    }
                }
                // 3) Декодер кончился — сигналим энкодеру конец входа.
                if (decoderDone && !encoderEosSignaled) {
                    encoderEosSignaled = true
                    try {
                        enc.signalEndOfInputStream()
                    } catch (e: IllegalStateException) {
                        Log.w(TAG, "encoder refused end-of-input signal; draining to timeout", e)
                    }
                }
                // 4) Дренируем энкодер в муксер.
                var encIndex = enc.dequeueOutputBuffer(bufferInfo, 10_000)
                var drainedAny = false
                while (encIndex >= 0) {
                    drainedAny = true
                    val isConfig = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    val isEos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (!isConfig && bufferInfo.size > 0) {
                        if (videoMuxTrack < 0) {
                            videoMuxTrack = mux.addTrack(enc.outputFormat)
                            maybeStartMuxer()
                        }
                        if (firstVideoPts < 0) firstVideoPts = bufferInfo.presentationTimeUs
                        lastVideoPts = bufferInfo.presentationTimeUs
                        if (muxStarted) {
                            val outBuffer = enc.getOutputBuffer(encIndex)!!
                            val shifted = MediaCodec.BufferInfo().apply {
                                set(
                                    bufferInfo.offset, bufferInfo.size,
                                    maxOf(0L, bufferInfo.presentationTimeUs - firstVideoPts), 0,
                                )
                            }
                            mux.writeSampleData(videoMuxTrack, outBuffer, shifted)
                        }
                        if (muxStarted) copyAudioDue(lastVideoPts)
                    }
                    enc.releaseOutputBuffer(encIndex, false)
                    if (isEos) {
                        encoderDone = true
                        break
                    }
                    encIndex = enc.dequeueOutputBuffer(bufferInfo, 0)
                }
                if (encIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && videoMuxTrack < 0) {
                    videoMuxTrack = mux.addTrack(enc.outputFormat)
                    maybeStartMuxer()
                }
                if (!encoderDone && decoderDone) {
                    // Страховка от молчащего энкодера: хвост без EOS не должен вешать отправку.
                    if (drainedAny) emptyDrainsAfterEos = 0 else emptyDrainsAfterEos++
                    if (emptyDrainsAfterEos > 300) {
                        Log.w(TAG, "encoder drain timed out after decoder EOS")
                        encoderDone = true
                    }
                }
            }
            // Остаток звука после последнего кадра видео.
            if (muxStarted && !audioEos) copyAudioDue(Long.MAX_VALUE)
            if (muxStarted) mux.stop()
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }
}
