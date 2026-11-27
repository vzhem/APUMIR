package com.vladimir.messenger.ui.navigation

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.motion.AnimationPreferences
import com.vladimir.messenger.ui.motion.AnimationSettings
import com.vladimir.messenger.ui.screens.settings.AnimationSettingsCard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnimationSettingsInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val original by lazy { AnimationSettings.init(context); AnimationSettings.state.value }
    private fun control(id: Int) = compose.onNodeWithContentDescription(context.getString(id))
    @After fun restore() { AnimationSettings.set(context, original) }

    @Test fun presetsAndIndividualChoicesPersistAndUpdateImmediately() {
        original
        AnimationSettings.set(context, AnimationPreferences.all(false))
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { AnimationSettingsCard() } }
        control(R.string.motion_all).performScrollTo().assertIsDisplayed().assertIsOff().performClick()
        control(R.string.motion_avatars).performScrollTo().assertIsOn()
        control(R.string.motion_gif_chat).performScrollTo().assertIsOn().performClick()
        control(R.string.motion_all).performScrollTo().assertIsOff()
        compose.runOnIdle {
            assertEquals(AnimationPreferences.all(true).copy(gifChat = false), AnimationSettings.state.value)
            val prefs = context.getSharedPreferences("apu_animation_preferences", Context.MODE_PRIVATE)
            assertEquals(true, prefs.getBoolean("avatars", false))
            assertEquals(false, prefs.getBoolean("gif_chat", true))
        }
        control(R.string.motion_all).performScrollTo().performClick()
        control(R.string.motion_all).assertIsOn().performClick()
        control(R.string.motion_stories).performScrollTo().assertIsOff()
        compose.runOnIdle { assertEquals(AnimationPreferences.all(false), AnimationSettings.state.value) }
    }
    @Test fun automaticSavingIsOptInAndThresholdCanBeChanged() {
        original
        AnimationSettings.set(context, AnimationPreferences())
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { AnimationSettingsCard() } }
        control(R.string.motion_auto_saving).performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText(context.getString(R.string.motion_battery_threshold, 30)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.motion_threshold_up)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.motion_battery_threshold, 31)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(true, AnimationSettings.state.value.autoSaving)
            assertEquals(31, AnimationSettings.state.value.batteryThreshold)
            val prefs = context.getSharedPreferences("apu_animation_preferences", Context.MODE_PRIVATE)
            assertEquals(31, prefs.getInt("battery_threshold", 0))
        }
    }

}
