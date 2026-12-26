package com.vladimir.messenger.data.notification

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.MessengerApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Плашка «На связи» и её выключатель в настройках (владелец 2026-12-22:
 * «уведомление всегда весит там и человеку мешает»). Проверяем на настоящем
 * Android: каналы с нужными важностями существуют, выбор переключает канал
 * плашки, а сам переключатель хранится между запусками.
 */
@RunWith(AndroidJUnit4::class)
class ServiceStatusNotificationsInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("p2p_prefs", Context.MODE_PRIVATE)
    private val originalExists by lazy { prefs.contains("hide_service_status_notification") }
    private val original by lazy { prefs.getBoolean("hide_service_status_notification", false) }

    @Before fun ensureChannels() {
        originalExists; original
        ServiceStatusNotifications.ensureChannels(context)
    }

    @After fun restore() {
        val editor = prefs.edit()
        if (originalExists) editor.putBoolean("hide_service_status_notification", original)
        else editor.remove("hide_service_status_notification")
        editor.commit()
    }

    @Test fun bothChannelsExistWithExpectedImportance() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val visible = manager.getNotificationChannel(MessengerApplication.CHANNEL_SERVICE_ID)
        assertEquals(NotificationManager.IMPORTANCE_MIN, visible.importance)
        val hidden = manager.getNotificationChannel(ServiceStatusNotifications.HIDDEN_CHANNEL_ID)
        assertEquals(NotificationManager.IMPORTANCE_NONE, hidden.importance)
    }

    @Test fun hiddenByDefaultUntilTheOwnerTurnsItOn() {
        // Владелец 2026-12-22: «было по умолчанию выключено и не показывало».
        prefs.edit().remove("hide_service_status_notification").commit()
        assertEquals(true, ServiceStatusNotifications.isHidden(context))
        assertEquals(
            ServiceStatusNotifications.HIDDEN_CHANNEL_ID,
            ServiceStatusNotifications.channelId(context),
        )
    }

    @Test fun switchMovesPillToHiddenChannelAndBack() {
        prefs.edit().putBoolean("hide_service_status_notification", false).commit()
        assertEquals(
            MessengerApplication.CHANNEL_SERVICE_ID,
            ServiceStatusNotifications.channelId(context),
        )
        prefs.edit().putBoolean("hide_service_status_notification", true).commit()
        assertEquals(
            ServiceStatusNotifications.HIDDEN_CHANNEL_ID,
            ServiceStatusNotifications.channelId(context),
        )
    }

    @Test fun hiddenSurvivesRestartAsStoredChoice() {
        prefs.edit().putBoolean("hide_service_status_notification", true).commit()
        assertEquals(true, ServiceStatusNotifications.isHidden(context))
        prefs.edit().putBoolean("hide_service_status_notification", false).commit()
        assertEquals(false, ServiceStatusNotifications.isHidden(context))
    }
}
