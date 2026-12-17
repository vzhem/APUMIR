package com.vladimir.messenger.data.file

import android.content.Context
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import com.vladimir.messenger.util.VideoNote
import java.io.File

/** Locates the unencrypted local copy used only for rendering a video-note bubble. */
object VideoNotePreviewFile {
    fun resolve(
        context: Context,
        transfer: FileTransferEntity,
        receivedFile: (FileTransferEntity) -> File?,
    ): File? {
        if (!VideoNote.isVideoNote(transfer.displayName)) return null
        val file = if (transfer.direction == "OUTGOING") {
            File(context.cacheDir, "shared/${transfer.displayName}")
        } else {
            receivedFile(transfer) ?: return null
        }
        return file.takeIf { it.isFile && it.length() > 0L }
    }
}
