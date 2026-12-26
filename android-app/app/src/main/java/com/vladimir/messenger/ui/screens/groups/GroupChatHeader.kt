package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuHeaderBubble
import com.vladimir.messenger.ui.components.ApuHeaderTextColor
import com.vladimir.messenger.ui.components.ApuHeaderMutedColor
import com.vladimir.messenger.ui.components.AvatarBitmaps
import com.vladimir.messenger.ui.components.PhotoSource
import com.vladimir.messenger.ui.components.PhotoViewer
import com.vladimir.messenger.ui.components.TopicIconCatalog
import com.vladimir.messenger.ui.components.TopicIconView
import com.vladimir.messenger.ui.theme.AvatarStore

/** Group header with a wrapped title and a tap-to-zoom group avatar. */
@Composable
internal fun GroupChatHeader(
    groupId: String,
    title: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    topicIcon: String? = null,
) {
    val avatars by AvatarStore.avatars.collectAsState()
    val avatarData = avatars["g:$groupId"]
    val bitmap = AvatarBitmaps.rememberAvatar(avatarData)
    var showAvatar by remember(groupId) { mutableStateOf(false) }

    if (showAvatar && !avatarData.isNullOrBlank()) {
        PhotoViewer(
            photos = listOf(PhotoSource.Encoded(avatarData)),
            onDismiss = { showAvatar = false },
        )
    }

    ApuHeaderBubble(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (topicIcon != null) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFE8EEF5)),
                    contentAlignment = Alignment.Center,
                ) {
                    TopicIconView(topicIcon.ifBlank { TopicIconCatalog.DEFAULT }, 26.dp)
                }
                Spacer(Modifier.size(8.dp))
            } else if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.group_avatar_view),
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { showAvatar = true },
                    contentScale = ContentScale.Crop,
                )
                Spacer(Modifier.size(8.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        lineHeight = 19.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = ApuHeaderTextColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = ApuHeaderMutedColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
