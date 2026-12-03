package com.vladimir.messenger.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.vladimir.messenger.data.diagnostics.TransferDiagnostics
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The user reviews and sends the draft in their own email app; APU sends nothing. */
object FeedbackMail {
    const val EMAIL = "1985vzhem@gmail.com"
    const val MAX_ATTACHMENTS = 10
    // Email limits include MIME overhead. Logs are separate and can add to this.
    const val MAX_MEDIA_BYTES = 18L * 1024 * 1024
    private const val DIR = "feedback"
    private const val LOGS_TIMEOUT_MS = 60_000L
    private const val TAG = "FeedbackMail"

    private fun dir(context: Context): File = File(context.cacheDir, DIR).apply { mkdirs() }

    /** Streams only selected image/video data, removes partial files on all failures. */
    suspend fun copyMedia(context: Context, uri: Uri, remainingBytes: Long): File? = withContext(Dispatchers.IO) {
        var file: File? = null
        var completed = false
        try {
            if (remainingBytes <= 0L) return@withContext null
            val mime = context.contentResolver.getType(uri)?.lowercase() ?: return@withContext null
            val image = mime.startsWith("image/") == true
            val video = mime.startsWith("video/") == true
            if (!image && !video) return@withContext null
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                ?.takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }
                ?: if (image) "jpg" else "mp4"
            val target = File(dir(context), "apu-${if (image) "photo" else "video"}-${System.nanoTime()}.$ext")
            file = target
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
            val withinLimit = input.use { source -> target.outputStream().use { copyWithLimit(source, it, remainingBytes) } }
            currentCoroutineContext().ensureActive()
            if (!withinLimit || target.length() == 0L) return@withContext null
            completed = true
            target
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Unable to copy selected media")
            null
        } finally {
            if (!completed) file?.delete()
        }
    }

    /** Logs contain diagnostics rather than chat text or keys. Null means no draft should be opened. */
    suspend fun writeLogs(context: Context): File? = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(LOGS_TIMEOUT_MS) {
                val snapshot = TransferDiagnostics.collect(context.applicationContext)
                currentCoroutineContext().ensureActive()
                val file = File(dir(context), "apu-logs-${System.nanoTime()}.txt")
                try {
                    file.writeText(snapshot.report)
                    currentCoroutineContext().ensureActive()
                    file
                } catch (error: Exception) {
                    file.delete()
                    throw error
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Unable to prepare diagnostics")
            null
        }
    }

    /** Builds the actual draft. Reject missing attachments rather than silently omitting them. */
    internal fun buildIntent(context: Context, subject: String, body: String, attachments: List<File>): Intent {
        require(attachments.all { it.isFile && it.length() > 0L })
        val uris = attachments.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
        return if (uris.isEmpty()) {
            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(EMAIL)}")).apply {
                putExtra(Intent.EXTRA_EMAIL, arrayOf(EMAIL))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, body)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "message/rfc822"
                putExtra(Intent.EXTRA_EMAIL, arrayOf(EMAIL))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, body)
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                clipData = ClipData.newRawUri("attachment", uris.first()).also { clip ->
                    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    /** Returns true only when the chooser was opened, not when email was sent. */
    fun send(context: Context, subject: String, body: String, attachments: List<File>): Boolean {
        return try {
        val draft = buildIntent(context, subject, body, attachments)
        // Only offer apps that handle mailto as well as this draft, so a photo
        // or messaging share target cannot accidentally receive diagnostics.
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val mailPackages = pm.queryIntentActivities(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")), 0)
            .map { it.activityInfo.packageName }.toSet()
        @Suppress("DEPRECATION")
        val targets = pm.queryIntentActivities(draft, 0).map { it.activityInfo.packageName }
            .distinct().filter { it in mailPackages }
        if (targets.isEmpty()) return false
        val choices = targets.map { Intent(draft).setPackage(it) }
        val chooser = Intent.createChooser(choices.first(), subject).apply {
            if (choices.size > 1) putExtra(Intent.EXTRA_INITIAL_INTENTS, choices.drop(1).toTypedArray())
            clipData = draft.clipData
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        true
    } catch (error: ActivityNotFoundException) {
        Log.w(TAG, "No email application could open the draft")
        false
    } catch (error: Exception) {
        Log.w(TAG, "Could not open the email draft")
        false
        }
    }
}
