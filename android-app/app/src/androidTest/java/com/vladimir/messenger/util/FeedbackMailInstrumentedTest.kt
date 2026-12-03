package com.vladimir.messenger.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Checks draft data and provider access; it does not send an email. */
@RunWith(AndroidJUnit4::class)
class FeedbackMailInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = File(context.cacheDir, "feedback").apply { mkdirs() }
    private val created = mutableListOf<File>()
    private fun fixture(name: String, content: String): File = File(root, name).apply {
        writeText(content); created.add(this)
    }
    @After fun cleanup() { created.forEach { it.delete() } }

    @Test fun draftWithTextAndAttachmentsHasRecipientAndReadableUris() {
        val files = listOf(fixture("feedback-test-photo.jpg", "photo"),
            fixture("feedback-test-video.mp4", "video"), fixture("feedback-test-logs.txt", "logs"))
        val draft = FeedbackMail.buildIntent(context, "subject", "comment", files)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, draft.action)
        assertEquals("message/rfc822", draft.type)
        assertArrayEquals(arrayOf("1985vzhem@gmail.com"), draft.getStringArrayExtra(Intent.EXTRA_EMAIL))
        assertEquals("subject", draft.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals("comment", draft.getStringExtra(Intent.EXTRA_TEXT))
        @Suppress("DEPRECATION")
        val streams = requireNotNull(draft.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals(3, streams.size)
        assertEquals(3, requireNotNull(draft.clipData).itemCount)
        assertTrue(draft.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        streams.forEachIndexed { index, uri ->
            assertEquals("content", uri.scheme)
            assertEquals(uri, draft.clipData!!.getItemAt(index).uri)
            assertEquals(files[index].readText(), context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
        }
    }

    @Test fun missingAttachmentsFailInsteadOfBeingSilentlyOmitted() {
        val missing = File(root, "missing-feedback-test.jpg")
        assertFalse(missing.exists())
        assertFalse(FeedbackMail.send(context, "subject", "comment", listOf(missing)))
        val mailto = FeedbackMail.buildIntent(context, "subject", "comment", emptyList())
        assertEquals(Intent.ACTION_SENDTO, mailto.action)
        assertEquals("mailto", mailto.data?.scheme)
        assertArrayEquals(arrayOf("1985vzhem@gmail.com"), mailto.getStringArrayExtra(Intent.EXTRA_EMAIL))
    }

    @Test fun mediaCopiesStayBoundedAndPreserveType() = runBlocking {
        val photo = fixture("feedback-source-test.jpg", "abcd")
        val video = fixture("feedback-source-test.mp4", "video")
        val text = fixture("feedback-source-test.txt", "logs")
        fun uri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val photoCopy = requireNotNull(FeedbackMail.copyMedia(context, uri(photo), 4))
        val videoCopy = requireNotNull(FeedbackMail.copyMedia(context, uri(video), 5))
        created.add(photoCopy); created.add(videoCopy)
        assertTrue(photoCopy.name.startsWith("apu-photo-")); assertTrue(videoCopy.name.startsWith("apu-video-"))
        assertEquals("abcd", photoCopy.readText()); assertEquals("video", videoCopy.readText())
        val before = root.listFiles()!!.map { it.name }.toSet()
        assertNull(FeedbackMail.copyMedia(context, uri(video), 4))
        assertNull(FeedbackMail.copyMedia(context, uri(text), 10))
        assertEquals(before, root.listFiles()!!.map { it.name }.toSet())
    }
}
