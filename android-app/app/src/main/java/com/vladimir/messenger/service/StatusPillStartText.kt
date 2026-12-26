package com.vladimir.messenger.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.notification.ServiceStatusNotifications

/**
 * Плашка «На связи» фоновой службы: на какой канал её выводить и с каким
 * стартовым текстом. Отдельным файлом, чтобы не растить god-файл
 * `CoreServerService.kt` (правило check-god-files).
 */

/** Канал плашки по текущему выбору человека (см. [ServiceStatusNotifications]). */
fun statusPillChannelId(context: Context): String =
    ServiceStatusNotifications.channelId(context)

/**
 * Стартовый текст плашки при очередном `onStartCommand`.
 *
 * Действие [ServiceStatusNotifications.ACTION_REFRESH_STATUS_NOTIFICATION]
 * приходит из настроек при смене видимости плашки (владелец 2026-12-22:
 * «уведомление всегда весит там и человеку мешает»): сервис работает и статус
 * уже известен, сбрасывать текст в «Подключение...» не нужно.
 */
fun statusPillStartText(action: String?, currentText: String): String =
    if (action == ServiceStatusNotifications.ACTION_REFRESH_STATUS_NOTIFICATION &&
        currentText.isNotEmpty()
    ) {
        currentText
    } else {
        "Подключение..."
    }

/**
 * Запасное скрытие плашки (владелец 2026-12-22: «не показывало», «сразу сделай
 * запасной вариант скрытия»). Скрытый канал прячет плашку на обычных Android,
 * но отдельные прошивки принудительно показывают уведомления foreground-служб.
 * Поэтому после `startForeground` (его требует система) служба сразу снимает
 * foreground-статус и убирает уведомление: плашки нет ни на какой прошивке.
 *
 * Служба продолжает работать как обычная: её поднимают будильник
 * EmergencyKeepAlive, FCM-пуш, START_STICKY и штатные перезапуски (reconnect).
 * Включённый в настройках показ плашки возвращает foreground-статус — см.
 * [ServiceStatusNotifications.ACTION_REFRESH_STATUS_NOTIFICATION].
 */
fun detachIfHidden(service: Service, notificationId: Int) {
    if (!ServiceStatusNotifications.isHidden(service)) return
    try {
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
    } catch (e: Exception) {
        Log.w("StatusPill", "stopForeground failed", e)
    }
    val manager = service.getSystemService(NotificationManager::class.java)
    manager?.cancel(notificationId)
}
