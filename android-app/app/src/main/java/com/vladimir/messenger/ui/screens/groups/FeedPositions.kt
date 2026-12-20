package com.vladimir.messenger.ui.screens.groups

internal object FeedPositions {
    fun <T> target(rows: List<T>, id: String, headers: Int, key: (T) -> String): Int {
        val position = rows.indexOfFirst { key(it) == id }
        return if (position < 0) -1 else position + headers
    }

    fun remaining(total: Int, last: Int?): Int =
        if (last == null) 0 else (total - last - 1).coerceAtLeast(0)
}
