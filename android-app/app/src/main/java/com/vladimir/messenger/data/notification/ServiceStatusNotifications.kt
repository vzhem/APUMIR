package com.vladimir.messenger.data.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.util.Log
import com.vladimir.messenger.MessengerApplication
import com.vladimir.messenger.service.CoreServerService

/**
 * Постоянное служебное уведомление «На связи» — плашка фоновой службы.
 *
 * Владелец 2026-12-22: «Можно сделать в настройках чтобы можно было выключить
 * это уведомление? Так как оно всегда весит там и человеку мешает. Но чтобы
 * если нужные уведомления например пришла смс то она появлялась бы.»
 * Переключатель в «Настройки → Уведомления» прячет только плашку: сообщения
 * и SOS идут по своим каналам ([MessengerApplication.CHANNEL_MESSAGES_ID],
 * [MessengerApplication.CHANNEL_SOS_ID]) и продолжают появляться.
 *
 * Как прячется. Foreground-сервис обязан держать уведомление, но его показ
 * принадлежит каналу: уведомление на канале с важностью IMPORTANCE_NONE в
 * шторку не выводится, а сервис продолжает работать в foreground. Важность
 * готового канала изменить нельзя, а пересоздание канала с тем же id
 * возвращает старые настройки — поэтому каналов два, как уже сделано для
 * звука/вибрации ([NotificationAlertChannels]): видимый и скрытый, а плашка
 * выводится на нужный по текущему выбору.
 *
 * Запасной вариант (владелец 2026-12-22: «сразу сделай запасной вариант
 * скрытия»): отдельные прошивки принудительно показывают уведомления
 * foreground-служб даже на скрытом канале. Поэтому скрытие доводит дело до
 * конца и снаружи канала — см. `detachIfHidden` в `service/StatusPillStartText.kt`:
 * служба сразу снимает foreground-статус и убирает уведомление. Держит её
 * будильник EmergencyKeepAlive, FCM-пуш, START_STICKY и штатные перезапуски.
 */
object ServiceStatusNotifications {
    private const val TAG = "ServiceStatusNotif"

    private const val PREFS = "p2p_prefs"
    private const val KEY_HIDDEN = "hide_service_status_notification"

    /** Скрытый канал плашки: важность NONE — уведомление не показывается. */
    const val HIDDEN_CHANNEL_ID = "apu_service_status_hidden"

    /**
     * Показ плашки переключён в настройках: служба должна перепостить её с
     * текущим текстом на канал по новому выбору (см. `statusPillStartText`).
     */
    const val ACTION_REFRESH_STATUS_NOTIFICATION =
        "com.vladimir.messenger.action.REFRESH_STATUS_NOTIFICATION"

    /**
     * Плашка скрыта (переключатель показа в настройках выключен).
     *
     * По умолчанию — СКРЫТА (владелец 2026-12-22: «сделай чтобы это уведомление
     * было по умолчанию выключено и не показывало»): пока человек сам не включил
     * показ, плашки в шторке нет. Явный выбор (включить/выключить) хранится и
     * переживает перезапуски.
     */
    fun isHidden(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDDEN, true)

    /** Канал, на котором плашка выводится по текущему выбору. */
    fun channelId(context: Context): String =
        if (isHidden(context)) HIDDEN_CHANNEL_ID else MessengerApplication.CHANNEL_SERVICE_ID

    /**
     * Новый выбор в настройках: сохранить и перепостить плашку. Пост с тем же
     * номером переносит уведомление на канал по новому выбору, а служба
     * перепостит его с текущим текстом — см. [ACTION_REFRESH_STATUS_NOTIFICATION].
     */
    fun setHidden(context: Context, hidden: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIDDEN, hidden)
            .apply()
        refresh(context)
    }

    /** Оба канала создаются при старте приложения. */
    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Раунд 142: видимая плашка — МИНИМАЛЬНАЯ важность: без иконки в
        // статус-баре, без звука, в самом низу шторки.
        val visible = NotificationChannel(
            MessengerApplication.CHANNEL_SERVICE_ID,
            "Фоновая связь (служебное)",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Признак работающей фоновой связи APU"
            setShowBadge(false)
        }
        manager.createNotificationChannel(visible)
        // Скрытый двойник: тот же смысл, но IMPORTANCE_NONE не выводится в шторку.
        val hiddenChannel = NotificationChannel(
            HIDDEN_CHANNEL_ID,
            "Фоновая связь (служебное, скрытая)",
            NotificationManager.IMPORTANCE_NONE,
        ).apply {
            description = "Признак работающей фоновой связи APU — без показа в шторке"
            setShowBadge(false)
        }
        manager.createNotificationChannel(hiddenChannel)
    }

    /** Служба должна перепостить плашку с текущим текстом. */
    private fun refresh(context: Context) {
        try {
            val intent = Intent(context, CoreServerService::class.java)
                .setAction(ACTION_REFRESH_STATUS_NOTIFICATION)
            context.startForegroundService(intent)
        } catch (e: Exception) {
            Log.w(TAG, "status pill refresh failed", e)
        }
    }
}
