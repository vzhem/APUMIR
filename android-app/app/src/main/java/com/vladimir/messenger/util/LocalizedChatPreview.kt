package com.vladimir.messenger.util

import android.content.Context
import com.vladimir.messenger.R

/** Uses the active app locale when file placeholders are shown in inbox previews. */
fun Context.localizedChatPreview(raw: String?): String? = ChatPreviews.human(
    raw,
    voiceLabel = getString(R.string.voice_record),
    videoNoteLabel = getString(R.string.chat_preview_video_note),
)
