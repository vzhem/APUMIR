package com.vladimir.messenger.ui.components

/** Целевой шаг выборки кадров и нижняя граница паузы, мс. Без Android-типов: проверяется JVM-тестом. */
private const val STICKER_FRAME_DELAY_MS = 90L
private const val STICKER_MAX_FRAMES = 12

internal fun stickerFrameCount(durationMs: Long): Int =
    (durationMs / STICKER_FRAME_DELAY_MS).coerceIn(4L, STICKER_MAX_FRAMES.toLong()).toInt()

internal fun stickerFrameDelayMs(durationMs: Long, frameCount: Int): Long =
    (durationMs / frameCount.coerceAtLeast(1)).coerceAtLeast(STICKER_FRAME_DELAY_MS)
