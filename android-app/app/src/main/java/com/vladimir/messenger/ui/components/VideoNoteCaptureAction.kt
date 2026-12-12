package com.vladimir.messenger.ui.components

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R

/** Remembers a camera-launch action and owns the round-video capture dialog. */
@Composable
fun rememberVideoNoteCaptureAction(onReady: (Uri) -> Unit): () -> Unit {
    var visible by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val readyNow by rememberUpdatedState(onReady)
    VideoNoteRecordingDialog(
        visible = visible,
        onDismiss = { visible = false },
        onReady = { uri ->
            visible = false
            readyNow(uri)
        },
        onError = {
            visible = false
            Toast.makeText(context, context.getString(R.string.video_note_prepare_failed), Toast.LENGTH_LONG).show()
        },
    )
    return { visible = true }
}

@Composable
fun VideoNoteRecordButton(enabled: Boolean, available: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(40.dp)) {
        Icon(
            Icons.Filled.Videocam,
            contentDescription = stringResource(R.string.video_note_record),
            tint = if (available) Color(0xFF5A6472) else Color(0xFF9AA3AF),
        )
    }
}
