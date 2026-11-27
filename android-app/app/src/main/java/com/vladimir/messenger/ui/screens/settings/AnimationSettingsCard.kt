package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.vladimir.messenger.ui.motion.AnimationPreferences
import com.vladimir.messenger.ui.motion.AnimationSettings
import com.vladimir.messenger.ui.motion.animationPreferences

@Composable
internal fun AnimationSettingsCard() {
    val context = LocalContext.current
    val settings = animationPreferences()
    ApuSettingsCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.motion_settings_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.motion_settings_hint), style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
        }
        MotionSwitch(R.string.motion_all, R.string.motion_all_hint, settings.allEnabled) {
            AnimationSettings.set(context, AnimationPreferences.all(it))
        }
        ApuSettingsDivider()
        MotionSwitch(R.string.motion_decorations, R.string.motion_decorations_hint, settings.decorations) {
            AnimationSettings.set(context, settings.copy(decorations = it))
        }
        MotionSwitch(R.string.motion_avatars, R.string.motion_avatars_hint, settings.avatars) {
            AnimationSettings.set(context, settings.copy(avatars = it))
        }
        MotionSwitch(R.string.motion_media, R.string.motion_media_hint, settings.media) {
            AnimationSettings.set(context, settings.copy(media = it))
        }
        MotionSwitch(R.string.motion_stories, R.string.motion_stories_hint, settings.storyAdvance) {
            AnimationSettings.set(context, settings.copy(storyAdvance = it))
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
        ApuPremiumSwitch(checked = checked, onCheckedChange = onChange,
            modifier = Modifier.semantics { contentDescription = label })
    }
}
