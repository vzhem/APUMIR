package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuSettingsCard
import com.vladimir.messenger.ui.components.ApuSettingsDivider
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.motion.AnimationSettings
import com.vladimir.messenger.ui.motion.chosenAnimationPreferences

@Composable
internal fun AnimationSettingsCard() {
    val context = LocalContext.current
    val settings = chosenAnimationPreferences()
    val battery by AnimationSettings.battery.collectAsStateWithLifecycle()
    ApuSettingsCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.motion_settings_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.motion_settings_hint), style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
        }
        MotionSwitch(R.string.motion_all, R.string.motion_all_hint, settings.allEnabled) {
            AnimationSettings.set(context, settings.withAllEffects(it))
        }
        ApuSettingsDivider()
        MotionSwitch(R.string.motion_decorations, R.string.motion_decorations_hint, settings.decorations) { AnimationSettings.set(context, settings.copy(decorations = it)) }
        MotionSwitch(R.string.motion_avatars, R.string.motion_avatars_hint, settings.avatars) { AnimationSettings.set(context, settings.copy(avatars = it)) }
        MotionSwitch(R.string.motion_gif_chat, R.string.motion_gif_chat_hint, settings.gifChat) { AnimationSettings.set(context, settings.copy(gifChat = it)) }
        MotionSwitch(R.string.motion_gif_picker, R.string.motion_gif_picker_hint, settings.gifPicker) { AnimationSettings.set(context, settings.copy(gifPicker = it)) }
        MotionSwitch(R.string.motion_sticker_chat, R.string.motion_sticker_chat_hint, settings.stickerChat) { AnimationSettings.set(context, settings.copy(stickerChat = it)) }
        MotionSwitch(R.string.motion_sticker_picker, R.string.motion_sticker_picker_hint, settings.stickerPicker) { AnimationSettings.set(context, settings.copy(stickerPicker = it)) }
        MotionSwitch(R.string.motion_stories, R.string.motion_stories_hint, settings.storyAdvance) { AnimationSettings.set(context, settings.copy(storyAdvance = it)) }
        MotionSwitch(R.string.motion_story_motion, R.string.motion_story_motion_hint, settings.storyMotion) { AnimationSettings.set(context, settings.copy(storyMotion = it)) }
        MotionSwitch(R.string.motion_transitions, R.string.motion_transitions_hint, settings.transitions) { AnimationSettings.set(context, settings.copy(transitions = it)) }
        MotionSwitch(R.string.motion_reactions, R.string.motion_reactions_hint, settings.reactions) { AnimationSettings.set(context, settings.copy(reactions = it)) }
        MotionSwitch(R.string.motion_message, R.string.motion_message_hint, settings.sendAppearance) { AnimationSettings.set(context, settings.copy(sendAppearance = it)) }
        MotionSwitch(R.string.motion_delete, R.string.motion_delete_hint, settings.deleteParticles) { AnimationSettings.set(context, settings.copy(deleteParticles = it)) }
        MotionSwitch(R.string.motion_wallpaper, R.string.motion_wallpaper_hint, settings.wallpaperEffect) { AnimationSettings.set(context, settings.copy(wallpaperEffect = it)) }
        ApuSettingsDivider()
        MotionSwitch(R.string.motion_stop_story_video, R.string.motion_stop_story_video_hint, settings.stopStoryVideo) { AnimationSettings.set(context, settings.copy(stopStoryVideo = it)) }
        MotionSwitch(R.string.motion_auto_saving, R.string.motion_auto_saving_hint, settings.autoSaving) { AnimationSettings.set(context, settings.copy(autoSaving = it)) }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (settings.autoSaving && battery != null && battery!! < settings.batteryThreshold) {
                Text(stringResource(R.string.motion_saving_active), style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
            }
            val label = stringResource(R.string.motion_battery_threshold, settings.batteryThreshold)
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                ApuTextAction(label = stringResource(R.string.motion_threshold_down),
                    enabled = settings.autoSaving && settings.batteryThreshold > 1,
                    onClick = { AnimationSettings.set(context, settings.copy(batteryThreshold = settings.batteryThreshold - 1)) })
                ApuTextAction(label = stringResource(R.string.motion_threshold_up),
                    enabled = settings.autoSaving && settings.batteryThreshold < 100,
                    onClick = { AnimationSettings.set(context, settings.copy(batteryThreshold = settings.batteryThreshold + 1)) })
            }
        }
    }
}

@Composable
private fun MotionSwitch(title: Int, hint: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
        }
        val label = stringResource(title)
        ApuPremiumSwitch(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = label })
    }
}
