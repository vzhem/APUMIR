package com.vladimir.messenger.util

/** Stable filename marker for short, round video messages sent as ordinary encrypted files. */
object VideoNote {
    private val NAME = Regex("""^video_note_[A-Za-z0-9-]{1,64}\.mp4$""")

    fun fileName(id: String): String {
        require(id.matches(Regex("""[A-Za-z0-9-]{1,64}"""))) { "Invalid video note id" }
        return "video_note_$id.mp4"
    }

    fun isVideoNote(displayName: String): Boolean = NAME.matches(displayName)
}
