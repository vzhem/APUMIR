package com.vladimir.messenger.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.vladimir.messenger.R

/** Adds the same full-screen photo viewer used by group avatars. */
@Composable
internal fun AvatarPhotoPreview(
    photo: String?,
    content: @Composable (Modifier) -> Unit,
) {
    var open by remember(photo) { mutableStateOf(false) }
    content(
        if (photo.isNullOrBlank()) Modifier else Modifier.clickable(
            onClickLabel = stringResource(R.string.avatar_photo_view),
            role = Role.Button,
        ) { open = true },
    )
    if (open && !photo.isNullOrBlank()) {
        PhotoViewer(photos = listOf(PhotoSource.Encoded(photo)), onDismiss = { open = false })
    }
}
