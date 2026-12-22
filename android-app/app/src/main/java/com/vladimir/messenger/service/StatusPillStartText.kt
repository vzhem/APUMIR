package com.vladimir.messenger.service

import android.content.Context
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
