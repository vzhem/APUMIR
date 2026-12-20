package com.vladimir.messenger.ui.components

import com.vladimir.messenger.data.gif.GifItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal typealias GifPage = Pair<List<GifItem>, String>

/** Main-thread owner: a cursor always belongs to the last first-page request. */
internal class GifSearchSession(
    private val fetch: suspend (String, String) -> GifPage?,
    private val save: suspend (String, GifPage) -> Unit,
    private val load: suspend (String) -> GifPage?,
) {
    private var job: Job? = null
    var query: String = ""
        private set

    fun close() {
        job?.cancel()
        job = null
    }

    fun request(
        scope: CoroutineScope,
        text: String,
        more: Boolean,
        cursor: String,
        start: () -> Unit,
        finish: (GifPage?, GifPage?) -> Unit,
    ) {
        if (more && (job?.isActive == true || cursor.isBlank())) return
        if (!more) {
            close()
            query = text.trim()
        }
        val term = query
        val pos = if (more) cursor else ""
        start()
        job = scope.launch {
            val result = fetch(term, pos)
            ensureActive()
            if (!more && result != null) {
                save(term, result)
            }
            val cached = if (!more && result == null) load(term) else null
            ensureActive()
            finish(result, cached)
        }
    }
}
