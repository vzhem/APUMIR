package com.vladimir.messenger.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.story.StoryStore

/** Never opens a video file or creates a decoder. An individual video can be played explicitly. */
@Composable
internal fun StoryVideoStill(story: StoryStore.Story, onPlay: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        StoryContentCanvas(story.text, story.photoB64,
            Brush.verticalGradient(listOf(Color.Black, Color.Black)), photoCircle = story.videoCircle)
        Column(Modifier.align(Alignment.BottomCenter).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (story.photoB64 == null) R.string.story_video_stopped_no_poster else R.string.story_video_stopped), color = Color.White)
            ApuPremiumButton(label = stringResource(R.string.story_video_play_once), onClick = onPlay)
        }
    }
}
