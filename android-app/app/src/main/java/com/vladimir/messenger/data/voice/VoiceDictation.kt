package com.vladimir.messenger.data.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Recognizer

/**
 * Диктовка текста в поле сообщения — «как в телеграм»: говоришь в микрофон,
 * и текст набирается сам. Всё считается на телефоне тем же Vosk, что
 * расшифровывает голосовые сообщения (`VoiceTranscriber`), звук наружу не
 * уходит. Владелец 2026-12-24: «добавить функцию для ВИП пользователей чтобы
 * они могли как в телеграм говорить в микрофон и текст набирался бы сам в
 * сообщение».
 *
 * Модель языка (русский для русской локали, английский для остальных) уже
 * живёт в приложении после первой расшифровки голосового; нет модели —
 * `VoiceTranscriber.loadModel` скачает её один раз, состояние [Preparing].
 *
 * [onText] получает ВСЮ распознанную фразу целиком (без уже набранного в
 * поле текста — его дописывает вызывающий) по мере речи, включая незаконченный
 * хвост; вызовы приходят на главный поток.
 */
object VoiceDictation {

    sealed interface State {
        data object Idle : State
        /** Модель распознавания готовится (качается или грузится). */
        data object Preparing : State
        data object Listening : State
    }

    enum class Error {
        /** Пакет «Голосовые в текст» не установлен или модель не скачалась. */
        MODEL_UNAVAILABLE,
        /** Микрофон занят или недоступен. */
        MIC_UNAVAILABLE,
        /** Распознаватель упал на этом фрагменте. */
        RECOGNIZE_FAILED,
    }

    private const val TAG = "VoiceDictation"
    private const val SAMPLE_RATE = 16000
    /** Потолок одной диктовки: две минуты непрерывной речи. */
    private const val MAX_MS = 2 * 60 * 1000L
    /** Кусок распознавателю — полсекунды, как в живом тексте звонка. */
    private const val CHUNK_BYTES = SAMPLE_RATE

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    @Volatile private var job: Job? = null
    @Volatile private var stopRequested = false

    /**
     * Начать диктовку. Повторный вызов во время слушания игнорируется —
     * остановка идёт через [stop].
     */
    fun start(context: Context, onText: (String) -> Unit, onError: (Error) -> Unit) {
        if (job?.isActive == true) return
        stopRequested = false
        _state.value = State.Preparing
        val appContext = context.applicationContext
        job = scope.launch {
            val model = try {
                VoiceTranscriber.loadModel(appContext)
            } catch (e: Exception) {
                Log.w(TAG, "model load failed: ${e.message}")
                null
            }
            if (model == null) {
                _state.value = State.Idle
                postError(onError, Error.MODEL_UNAVAILABLE)
                return@launch
            }
            listen(model, onText, onError)
        }
    }

    /** Остановить диктовку: распознанный хвост успевает дойти до [onText]. */
    fun stop() {
        stopRequested = true
    }

    @SuppressLint("MissingPermission")
    private fun listen(
        model: org.vosk.Model,
        onText: (String) -> Unit,
        onError: (Error) -> Unit,
    ) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            _state.value = State.Idle
            postError(onError, Error.MIC_UNAVAILABLE)
            return
        }
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, CHUNK_BYTES * 2),
            )
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord create failed: ${e.message}")
            null
        }
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder?.release()
            _state.value = State.Idle
            postError(onError, Error.MIC_UNAVAILABLE)
            return
        }
        val recognizer = try {
            Recognizer(model, SAMPLE_RATE.toFloat())
        } catch (e: Exception) {
            Log.w(TAG, "recognizer create failed: ${e.message}")
            recorder.release()
            _state.value = State.Idle
            postError(onError, Error.RECOGNIZE_FAILED)
            return
        }
        try {
            recorder.startRecording()
        } catch (e: Exception) {
            Log.w(TAG, "recorder start failed: ${e.message}")
            recorder.release()
            recognizer.close()
            _state.value = State.Idle
            postError(onError, Error.MIC_UNAVAILABLE)
            return
        }
        _state.value = State.Listening
        val confirmed = StringBuilder()
        var lastSpoken = ""
        val chunk = ByteArray(CHUNK_BYTES)
        val startedAt = System.currentTimeMillis()
        try {
            while (true) {
                if (stopRequested || System.currentTimeMillis() - startedAt >= MAX_MS) break
                if (!scope.isActive) break
                val read = recorder.read(chunk, 0, chunk.size)
                if (read <= 0) continue
                val data = if (read == chunk.size) chunk else chunk.copyOf(read)
                if (recognizer.acceptWaveForm(data, read)) {
                    val text = JSONObject(recognizer.result).optString("text").trim()
                    if (text.isNotEmpty()) {
                        confirmed.append(text).append(' ')
                        val spoken = confirmed.toString().trim()
                        lastSpoken = spoken
                        postText(onText, spoken)
                    }
                } else {
                    val partial = JSONObject(recognizer.partialResult).optString("partial").trim()
                    val spoken = (confirmed.toString() + partial).trim()
                    if (spoken != lastSpoken) {
                        lastSpoken = spoken
                        postText(onText, spoken)
                    }
                }
            }
            val tail = JSONObject(recognizer.finalResult).optString("text").trim()
            if (tail.isNotEmpty()) {
                confirmed.append(tail)
                postText(onText, confirmed.toString().trim())
            }
        } catch (e: Exception) {
            Log.w(TAG, "dictation loop failed: ${e.message}")
            postError(onError, Error.RECOGNIZE_FAILED)
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            runCatching { recognizer.close() }
            _state.value = State.Idle
        }
    }

    private fun postText(onText: (String) -> Unit, text: String) {
        mainHandler.post { onText(text) }
    }

    private fun postError(onError: (Error) -> Unit, error: Error) {
        mainHandler.post { onError(error) }
    }
}
