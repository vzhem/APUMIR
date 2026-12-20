package com.vladimir.messenger.ui.components

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class GifSearchSessionTest {
    @Test fun latestWinsEvenWhenOldFetchIgnoresCancellation() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val seen = mutableListOf<String>()
        val session = GifSearchSession({ term, _ ->
            if (term.isEmpty()) withContext(NonCancellable) { gate.await() }
            emptyList<com.vladimir.messenger.data.gif.GifItem>() to term
        }, { _, _ -> }, { null })
        fun submit(term: String) = session.request(this, term, false, "", {}) { page, _ ->
            seen.add(page!!.second)
        }
        submit("")
        yield()
        submit("cat")
        yield()
        gate.complete(Unit)
        yield()
        yield()
        assertEquals(listOf("cat"), seen)
    }

    @Test fun cursorBelongsToFirstPageAndClearingResetsIt() = runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        val session = GifSearchSession({ term, pos -> calls.add(term to pos); null }, { _, _ -> }, { null })
        fun search(text: String, more: Boolean, cursor: String) =
            session.request(this, text, more, cursor, {}) { _, _ -> }
        search(" cat ", false, "stale")
        yield()
        search("", true, "page2")
        search("", true, "page2")
        yield()
        search("", false, "page3")
        yield()
        search("", true, "")
        yield()
        assertEquals(listOf("cat" to "", "cat" to "page2", "" to ""), calls)
    }

    @Test fun closeCancelsPendingResults() = runBlocking {
        val session = GifSearchSession({ _, _ -> yield(); null }, { _, _ -> }, { null })
        var finished = false
        session.request(this, "cat", false, "", {}) { _, _ -> finished = true }
        yield()
        session.close()
        yield()
        assertEquals(false, finished)
    }
}
