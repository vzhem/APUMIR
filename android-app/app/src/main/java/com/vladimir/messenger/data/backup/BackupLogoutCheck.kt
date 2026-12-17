package com.vladimir.messenger.data.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Read-only backup check used before leaving the current profile. */
data class BackupLogoutStatus(
    val found: Boolean,
    val lastSavedAtMs: Long,
    val needsUpdate: Boolean,
)

object BackupLogoutCheck {
    private const val TAG = "BackupLogoutCheck"
    private const val MANUAL_BACKUP_MAX_AGE_DAYS = 30L
    private val filenameStamp = Regex("_(\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2})\\.apubak$", RegexOption.IGNORE_CASE)

    /** Checks readable SAF documents by APUBAK signature; does not alter files or permissions. */
    fun inspect(context: Context, nowMs: Long = System.currentTimeMillis()): BackupLogoutStatus {
        val app = context.applicationContext
        val resolver = app.contentResolver
        val schedule = BackupSchedule.state(app)
        val scheduledUri = BackupSchedule.targetUri(app)
        val candidates = LinkedHashSet<Uri>()
        scheduledUri?.let(candidates::add)
        resolver.persistedUriPermissions
            .filter { it.isReadPermission && it.uri.scheme == "content" }
            .forEach { candidates.add(it.uri) }

        val validBackups = mutableListOf<Long?>()
        for (uri in candidates) {
            try {
                if (!isApuBackup(app, uri)) continue
                val providerTime = providerModifiedAt(app, uri)
                val filenameTime = timestampFromName(displayName(app, uri))
                val scheduleTime = if (uri == scheduledUri && schedule.enabled) {
                    maxOf(schedule.lastOkAtMs, schedule.enabledAtMs)
                } else 0L
                validBackups += listOf(providerTime, filenameTime, scheduleTime)
                    .filter { it > 0L }
                    .maxOrNull()
            } catch (e: Exception) {
                // A stale SAF permission or a cloud provider going offline is an expected per-file failure.
                Log.w(TAG, "backup check failed for a saved document: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        val savedAt = validBackups.filterNotNull().maxOrNull()
        val ageLimitDays = if (schedule.enabled) schedule.period.days else MANUAL_BACKUP_MAX_AGE_DAYS
        val hasUsableTimestamp = validBackups.isNotEmpty() && savedAt != null && savedAt <= nowMs
        val fresh = hasUsableTimestamp && nowMs - savedAt!! <= TimeUnit.DAYS.toMillis(ageLimitDays)
        return BackupLogoutStatus(
            found = validBackups.isNotEmpty(),
            lastSavedAtMs = savedAt ?: 0L,
            needsUpdate = !fresh,
        )
    }

    private fun isApuBackup(context: Context, uri: Uri): Boolean {
        val head = ByteArray(BackupCipher.MAGIC.length)
        var read = 0
        context.contentResolver.openInputStream(uri)?.use { input ->
            while (read < head.size) {
                val count = input.read(head, read, head.size - read)
                if (count <= 0) break
                read += count
            }
        } ?: return false
        return read == head.size && String(head, Charsets.US_ASCII) == BackupCipher.MAGIC
    }

    private fun providerModifiedAt(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null,
            null,
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            if (cursor.moveToFirst() && index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else 0L
        } ?: 0L
    }.onFailure {
        Log.w(TAG, "could not read backup modification time: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(0L)

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else ""
                } else ""
            } ?: ""
    }.onFailure {
        Log.w(TAG, "could not read backup filename: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault("")

    private fun timestampFromName(name: String): Long {
        val stamp = filenameStamp.find(name)?.groupValues?.getOrNull(1) ?: return 0L
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).apply { isLenient = false }.parse(stamp)?.time ?: 0L
        }.getOrDefault(0L)
    }
}
