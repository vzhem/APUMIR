package com.vladimir.messenger.ui.screens.channels

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.ui.components.AvatarBitmaps
import com.vladimir.messenger.ui.components.AvatarPhotoPreview
import com.vladimir.messenger.ui.theme.AvatarStore

@Composable
internal fun ChannelHeaderAvatar(channelId: String) {
    val avatars by AvatarStore.avatars.collectAsStateWithLifecycle()
    val photo = avatars["g:$channelId"]
    val bitmap = AvatarBitmaps.rememberAvatar(photo) ?: return
    AvatarPhotoPreview(photo) { previewTap ->
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(34.dp).clip(CircleShape).then(previewTap),
        )
    }
    Spacer(Modifier.width(8.dp))
}
