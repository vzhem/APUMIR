package com.vladimir.messenger.data.call

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Режим отправителя видео: интервал между кадрами и вилка качества JPEG.
 * [level] растёт при потерях у собеседника и медленно сползает обратно,
 * когда канал выровнялся (гистерезис — иначе режим дёргался бы туда-сюда).
 */
data class VideoAdaptation(
    val intervalMs: Long,
    val qualityStart: Int,
    val qualityMin: Int,
    val level: Int,
) {
    companion object {
        /** Обычный режим: как было до адаптации (120 мс, JPEG 42→22). */
        val DEFAULT = VideoAdaptation(intervalMs = 120L, qualityStart = 42, qualityMin = 22, level = 0)

        private val LEVEL_1 = VideoAdaptation(intervalMs = 250L, qualityStart = 34, qualityMin = 20, level = 1)
        private val LEVEL_2 = VideoAdaptation(intervalMs = 450L, qualityStart = 26, qualityMin = 16, level = 2)

        fun at(level: Int): VideoAdaptation = when (level) {
            0 -> DEFAULT
            1 -> LEVEL_1
            else -> LEVEL_2
        }
    }
}

/**
 * Адаптация видео звонка по потерям у собеседника (п. V 2026-12-27).
 *
 * До этого отправитель всегда слал одинаково (120 мс, JPEG до 3,5 КБ) —
 * при плохом канале лишние кадры просто терялись в сети, а картина у
 * собеседника дёргалась. Теперь контур замкнут без смены транспорта:
 *
 * - Приём: [onRemoteVideoSeq] считает пропуски seq видео за окно ~2 с
 *   и шлёт отправителю [sendFeedback] долю потерь (промилле) пакетом
 *   `CallWire.Packet.Feedback` по существующему контрольному каналу.
 *   Старые сборки такой kind не знают и отбрасывают — у них прежнее поведение.
 * - Отправка: [onRemoteFeedback] двигает уровень — при ≥15% потерь сразу
 *   вниз (реже кадры, ниже качество), при ≤3% три окна подряд — на уровень
 *   вверх. Состояние отдаётся UI в [state]; его читают все три продюсера
 *   кадров (камера, камера с фоном, демонстрация экрана).
 *
 * Новый поток видео (seq откатился и была пауза) сбрасывает и счётчики,
 * и уровень: новый звонок не наследует режим предыдущего.
 */
class CallVideoAdaptation(
    private val sendFeedback: (lossPermille: Int) -> Unit,
) {
    val state = MutableStateFlow(VideoAdaptation.DEFAULT)

    // Приёмная статистика (окно).
    private var lastIndex = -1L
    private var lastFrameAtMs = 0L
    private var windowStartMs = 0L
    private var received = 0
    private var lost = 0

    // Отправительская адаптация.
    private var goodWindows = 0

    /**
     * Принятый (расшифрованный) кадр видео собеседника. Вызывать после
     * успешной проверки подлинности — иначе чужие seq испортят статистику.
     */
    fun onRemoteVideoSeq(wireSeq: Long, nowMs: Long) {
        val index = wireSeq - CallVideo.SEQ_BASE
        if (index < 0) return
        val feedbackPermille: Int? = synchronized(this) {
            if (lastIndex < 0 || (index < lastIndex && nowMs - lastFrameAtMs > STREAM_RESET_GAP_MS)) {
                // Новый поток: счётчики и уровень отправителя начинаются заново.
                lastIndex = index
                received = 0
                lost = 0
                goodWindows = 0
                windowStartMs = nowMs
                if (state.value.level != 0) state.value = VideoAdaptation.DEFAULT
            } else if (index > lastIndex) {
                lost += (index - lastIndex - 1).coerceIn(0, MAX_GAP).toInt()
                lastIndex = index
            }
            received++
            lastFrameAtMs = nowMs
            if (windowStartMs == 0L) windowStartMs = nowMs
            if (nowMs - windowStartMs >= WINDOW_MS) {
                val total = received + lost
                val permille = if (total >= MIN_SAMPLES) lost * 1000 / total else null
                received = 0
                lost = 0
                windowStartMs = nowMs
                permille
            } else {
                null
            }
        }
        // Отправка — вне блокировки: контрольный канал может писать в сокет.
        if (feedbackPermille != null) sendFeedback(feedbackPermille)
    }

    /** Потери наших кадров у собеседника: bad — сразу жестче, good трижды подряд — мягче. */
    fun onRemoteFeedback(lossPermille: Int) {
        val permille = lossPermille.coerceIn(0, 1000)
        synchronized(this) {
            val current = state.value
            val updated = when {
                permille >= BAD_PERMILLE -> {
                    goodWindows = 0
                    VideoAdaptation.at(current.level + 1)
                }
                permille <= GOOD_PERMILLE -> {
                    goodWindows++
                    if (goodWindows >= GOOD_WINDOWS_TO_RELAX && current.level > 0) {
                        goodWindows = 0
                        VideoAdaptation.at(current.level - 1)
                    } else {
                        current
                    }
                }
                else -> {
                    goodWindows = 0
                    current
                }
            }
            if (updated != current) state.value = updated
        }
    }

    private companion object {
        const val WINDOW_MS = 2_000L
        const val MIN_SAMPLES = 8
        const val MAX_GAP = 1_000L
        const val STREAM_RESET_GAP_MS = 3_000L
        const val BAD_PERMILLE = 150
        const val GOOD_PERMILLE = 30
        const val GOOD_WINDOWS_TO_RELAX = 3
    }
}
