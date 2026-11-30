package com.vladimir.messenger.data.maintenance

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.ArrayDeque

/** On-demand approximate totals only; never names, content, or link targets. */
internal object StorageSizeReport {
    data class Size(val bytes: Long, val partial: Boolean)

    fun measure(root: File, maxEntries: Int = 4096, budgetNs: Long = 200_000_000L): Size {
        if (Files.isSymbolicLink(root.toPath())) return Size(0, true)
        if (!root.exists()) return Size(0, false)
        if (!root.isDirectory) return Size(0, true)
        val pending = ArrayDeque<File>()
        pending.add(root)
        val start = System.nanoTime()
        var count = 0
        var bytes = 0L
        var partial = false
        while (pending.isNotEmpty()) {
            if (count >= maxEntries || System.nanoTime() - start >= budgetNs) { partial = true; break }
            val dir = pending.removeFirst()
            try {
                Files.newDirectoryStream(dir.toPath()).use { entries ->
                    for (path in entries) {
                        if (count >= maxEntries || System.nanoTime() - start >= budgetNs) { partial = true; break }
                        count++
                        if (Files.isSymbolicLink(path)) { partial = true; continue }
                        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) pending.add(path.toFile())
                        else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                            val length = Files.size(path).coerceAtLeast(0)
                            bytes = if (Long.MAX_VALUE - bytes < length) Long.MAX_VALUE else bytes + length
                        } else partial = true
                    }
                }
            } catch (_: Exception) {
                partial = true
                android.util.Log.w("StorageSizeReport", "bounded size scan incomplete")
            }
        }
        return Size(bytes, partial)
    }

    fun render(context: android.content.Context): String {
        val roots = listOf(
            "voice" to File(context.cacheDir, "voice"),
            "invite_apk" to File(context.cacheDir, "invite"),
            "image_cache" to File(context.cacheDir, "image_cache"),
            "story_video_drafts" to File(context.cacheDir, "story-video-drafts"),
        )
        return "Размеры выбранных каталогов (байты; partial=true — неполный обход, не сумма всего хранилища):\n" +
            roots.joinToString("\n", postfix = "\n") { (label, dir) ->
                val size = measure(dir)
                "$label=${size.bytes}; partial=${size.partial}"
            }
    }
}
