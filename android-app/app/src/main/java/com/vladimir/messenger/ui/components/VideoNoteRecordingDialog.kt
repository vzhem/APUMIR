package com.vladimir.messenger.ui.components

import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.vladimir.messenger.R
import com.vladimir.messenger.data.story.StoryVideoDraft
import com.vladimir.messenger.data.story.StoryVideoFiles
import com.vladimir.messenger.util.VideoNote
import java.io.File
import java.util.UUID

/** CameraX round-video capture, staged under a stable filename and handed to the normal encrypted file path. */
@Composable
fun VideoNoteRecordingDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onReady: (Uri) -> Unit,
    onError: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    StoryVideoCamera(
        circle = true,
        maxDurationMs = StoryVideoDraft.MAX_DURATION_MS,
        titleRes = R.string.video_note_recording_title,
        onDismiss = onDismiss,
        onRecorded = { source ->
            var staged: File? = null
            try {
                val directory = File(context.cacheDir, "shared")
                check(directory.isDirectory || directory.mkdirs()) { "Could not create video-note staging directory" }
                val destination = File(directory, VideoNote.fileName(UUID.randomUUID().toString()))
                staged = destination
                check(source.file.renameTo(destination)) { "Could not move recorded video into outgoing staging" }
                onDismiss()
                onReady(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destination))
            } catch (failure: Exception) {
                Log.w("VideoNoteCapture", "Cannot stage round video note", failure)
                staged?.delete()
                source.file.delete()
                onDismiss()
                onError()
            }
        },
    )
}
