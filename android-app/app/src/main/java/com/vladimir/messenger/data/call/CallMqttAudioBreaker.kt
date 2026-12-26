package com.vladimir.messenger.data.call

/**
 * Рубильник голосового фолбэка через одноразовые MQTT-сессии
 * (`RustBridge.sendMessageMqtt`): каждая попытка поднимает НОВОЕ соединение
 * с брокером и ждёт сброса публикации, а медиа-поток вызывался сюда на
 * каждую пачку (~120 мс), когда мост звонка и QUIC уже мертвы. После двух
 * отказов подряд попытки пропускаются [OPEN_MS] — мёртвый брокер не
 * штурмуется, а живой успевает вернуться. Аудит сети 2026-12-26.
 *
 * Используется только из медиа-потока звонка; синхронизация не нужна.
 */
class CallMqttAudioBreaker(private val openMs: Long = OPEN_MS) {
    private var failStreak = 0
    private var openUntilMs = 0L

    fun allows(nowMs: Long): Boolean = nowMs >= openUntilMs

    fun onResult(success: Boolean, nowMs: Long) {
        if (success) {
            failStreak = 0
            return
        }
        if (nowMs < openUntilMs) return
        failStreak++
        if (failStreak >= FAILURES_TO_OPEN) {
            openUntilMs = nowMs + openMs
            failStreak = 0
        }
    }

    companion object {
        const val OPEN_MS = 5_000L
        const val FAILURES_TO_OPEN = 2
    }
}
