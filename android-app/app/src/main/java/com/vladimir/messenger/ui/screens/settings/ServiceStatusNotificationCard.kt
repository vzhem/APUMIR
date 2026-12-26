package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.notification.ServiceStatusNotifications
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuSettingsCard
import com.vladimir.messenger.ui.components.ApuSettingsItem

/**
 * Переключатель постоянной плашки «На связи» в «Настройки → Уведомления».
 *
 * Владелец 2026-12-22: «это уведомление всегда весит там и человеку мешает»,
 * «сделай чтобы это уведомление было по умолчанию выключено и не показывало».
 * По умолчанию плашка скрыта; включатель нужен тем, кто хочет видеть
 * состояние связи. Выключатель прячет только плашку фоновой службы:
 * уведомления о сообщениях и SOS идут по своим каналам и продолжают
 * появляться (см. `ServiceStatusNotifications`).
 */
@Composable
fun ServiceStatusNotificationCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Настройка читается из SharedPreferences: перерисовку после нажатия
    // двигает эта же карточка (как в NotificationAlertSettingsCard).
    var revision by remember { mutableStateOf(0) }
    val hidden = remember(revision) { ServiceStatusNotifications.isHidden(context) }
    ApuSettingsCard(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        ApuSettingsItem(
            icon = Icons.Default.Info,
            title = stringResource(R.string.service_notification_title),
            subtitle = stringResource(R.string.service_notification_subtitle),
            trailingContent = {
                ApuPremiumSwitch(
                    checked = !hidden,
                    onCheckedChange = { show ->
                        ServiceStatusNotifications.setHidden(context, !show)
                        revision++
                    },
                )
            },
        )
    }
}
