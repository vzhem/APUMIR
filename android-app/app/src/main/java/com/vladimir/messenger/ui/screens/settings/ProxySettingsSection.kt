package com.vladimir.messenger.ui.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.data.settings.ProxyFeature
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuSettingsDivider

/**
 * Две строки про прокси: «Туннель через прокси» и «Настройки прокси».
 *
 * Скрыты по решению владельца (2026-11-25): «пока не вижу смысла использования
 * для нас». Перенесены из `SettingsScreen.kt` отдельным файлом, потому что тот
 * упёрся в потолок god-файла, а сам выключатель живёт в [ProxyFeature]: пока он
 * выключен, строк нет не только на экране, но и в поведении — туннель не
 * поднимается, перебор брокеров не включается, телефон остаётся на своём
 * relay-домене вместе с остальным роем (иначе он оказывался на публичном
 * брокере и в другой половине роя: отчёт CUBOT KINGKONG 9, 2026-11-25 11:03).
 */
@Composable
internal fun ProxySettingsSection(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpenProxyPool: () -> Unit,
) {
    if (!ProxyFeature.AVAILABLE) return
    ApuSettingsDivider()
    SettingsItem(
        icon = Icons.Default.VpnKey,
        title = stringResource(R.string.settings_proxy_tunnel),
        subtitle = stringResource(R.string.settings_proxy_tunnel_hint),
        trailingContent = {
            ApuPremiumSwitch(checked = enabled, onCheckedChange = onToggle)
        },
    )
    ApuSettingsDivider()
    // Настройка пула прокси стоит рядом с его переключателем.
    SettingsItem(
        icon = Icons.Default.Dns,
        title = stringResource(R.string.settings_proxy_manual),
        subtitle = stringResource(R.string.settings_proxy_manual_hint),
        onClick = onOpenProxyPool,
    )
}
