package com.vladimir.messenger.ui.navigation

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.R
import com.vladimir.messenger.data.swarm.NetworkPathSettings
import com.vladimir.messenger.ui.screens.settings.MessagesNetworkControls
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessagesNetworkDialogInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("p2p_prefs", Context.MODE_PRIVATE)
    private val originalExists by lazy { prefs.contains("network_ipv6_enabled") }
    private val original by lazy { prefs.getBoolean("network_ipv6_enabled", true) }

    @After fun restore() {
        val editor = prefs.edit()
        if (originalExists) editor.putBoolean("network_ipv6_enabled", original) else editor.remove("network_ipv6_enabled")
        editor.commit()
    }

    @Test fun ipv6SwitchIsHiddenWithoutChangingSavedPolicy() {
        originalExists; original
        prefs.edit().putBoolean("network_ipv6_enabled", false).commit()
        // Диалог «Сеть сообщений» растворён в экран сети (2026-12-28) —
        // те же строки теперь рендерит MessagesNetworkControls.
        compose.setContent { MessagesNetworkControls() }
        compose.onNodeWithText(context.getString(R.string.settings_network_ipv6_title)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.settings_network_ipv6_sub)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.settings_network_relay_only_title)).assertExists()
        compose.onNodeWithText(context.getString(R.string.settings_network_save_traffic_title)).assertExists()
        compose.onNodeWithText(context.getString(R.string.settings_network_broker_title)).assertExists()
        compose.runOnIdle { assertEquals(false, NetworkPathSettings.ipv6Enabled(context)) }
        prefs.edit().putBoolean("network_ipv6_enabled", true).commit()
        compose.runOnIdle {
            // Владелец 2026-12-22: IPv6 в транспорте временно выключен целиком
            // (Ipv6Feature.TRANSPORT_ENABLED=false) — сохранённая настройка не
            // читается, пока общий выключатель опущен, но и не переписывается.
            assertEquals(
                com.vladimir.messenger.data.settings.Ipv6Feature.TRANSPORT_ENABLED,
                NetworkPathSettings.ipv6Enabled(context),
            )
        }
        compose.runOnIdle {
            assertEquals(true, prefs.getBoolean("network_ipv6_enabled", true))
        }
    }
}
