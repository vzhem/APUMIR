package com.vladimir.messenger.service

import com.vladimir.messenger.data.notification.ServiceStatusNotifications
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Плашка «На связи»: стартовый текст при обычном запуске службы и при
 * переключении её видимости в настройках (владелец 2026-12-22).
 */
class StatusPillStartTextTest {
    @Test fun refreshKeepsCurrentText() {
        assertEquals(
            "На связи - рядом 2 собеседника",
            statusPillStartText(
                ServiceStatusNotifications.ACTION_REFRESH_STATUS_NOTIFICATION,
                "На связи - рядом 2 собеседника",
            ),
        )
    }

    @Test fun refreshOnFreshServiceFallsBackToConnecting() {
        assertEquals(
            "Подключение...",
            statusPillStartText(ServiceStatusNotifications.ACTION_REFRESH_STATUS_NOTIFICATION, ""),
        )
    }

    @Test fun ordinaryStartShowsConnecting() {
        assertEquals("Подключение...", statusPillStartText(null, "На связи"))
        assertEquals("Подключение...", statusPillStartText("other.action", "На связи"))
    }
}
