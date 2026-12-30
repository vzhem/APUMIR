package com.vladimir.messenger.ui.screens.settings

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuSettingsDivider
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * История публичных IP телефона (задача 64): по тапу на строку «Публичный IP»
 * открывается окно со своими адресами — когда адрес впервые встретился и
 * когда виделся в последний раз. Живёт локально в тех же p2p_prefs, что и
 * остальные сетевые мелочи; сети не нужны, адреса не покидают телефон.
 *
 * Запись идёт из SettingsViewModel каждый раз, когда резолвится текущий
 * публичный адрес (отражение пиров или ipify): подряд идущий тот же адрес
 * обновляет «последний раз», новый или вернувшийся — поднимается наверх.
 */
object PublicIpHistoryStore {

    private const val KEY = "public_ip_history_v1"
    private const val MAX_ENTRIES = 100

    data class Entry(val ip: String, val firstSeenMs: Long, val lastSeenMs: Long)

    @Synchronized
    fun record(context: Context, ip: String) {
        val clean = ip.trim()
        if (clean.isBlank()) return
        val now = System.currentTimeMillis()
        val entries = loadLocked(context).toMutableList()
        val existing = entries.indexOfFirst { it.ip == clean }
        if (existing >= 0) {
            val old = entries.removeAt(existing)
            entries.add(0, old.copy(lastSeenMs = now))
        } else {
            entries.add(0, Entry(clean, now, now))
        }
        saveLocked(context, entries.take(MAX_ENTRIES))
    }

    fun load(context: Context): List<Entry> = synchronized(this) { loadLocked(context) }

    private fun loadLocked(context: Context): List<Entry> {
        val raw = context.getSharedPreferences("p2p_prefs", Context.MODE_PRIVATE)
            .getString(KEY, null)
            .orEmpty()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size != 3) {
                null
            } else {
                val ip = parts[0].trim()
                val first = parts[1].toLongOrNull()
                val last = parts[2].toLongOrNull()
                if (ip.isBlank() || first == null || last == null) null else Entry(ip, first, last)
            }
        }.toList()
    }

    private fun saveLocked(context: Context, entries: List<Entry>) {
        val raw = entries.joinToString("\n") { "${it.ip}|${it.firstSeenMs}|${it.lastSeenMs}" }
        context.getSharedPreferences("p2p_prefs", Context.MODE_PRIVATE)
            .edit().putString(KEY, raw).apply()
    }
}

/**
 * Строка «Публичный IP» в сетевой карточке настроек вместе с окном истории
 * по тапу. Вынесена из SettingsScreen (потолок god-файла).
 */
@Composable
internal fun PublicIpSettingsItem(publicIp: String?) {
    var showHistory by remember { mutableStateOf(false) }
    SettingsItem(
        icon = Icons.Default.Public,
        title = stringResource(R.string.settings_public_ip),
        subtitle = publicIp ?: stringResource(R.string.settings_public_ip_unknown),
        onClick = { showHistory = true },
    )
    if (showHistory) {
        PublicIpHistoryDialog(currentIp = publicIp, onDismiss = { showHistory = false })
    }
}

@Composable
private fun PublicIpHistoryDialog(currentIp: String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val copiedText = stringResource(R.string.toast_copied)
    val entries = remember { PublicIpHistoryStore.load(context) }
    val dateFormat = remember {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
    }
    val nowText = stringResource(R.string.settings_public_ip_current)
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_public_ip_history_title)) },
        text = {
            if (entries.isEmpty()) {
                Text(stringResource(R.string.settings_public_ip_history_empty))
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(entries, key = { it.ip }) { entry ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    clipboard.setText(AnnotatedString(entry.ip))
                                    Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                                }
                                .padding(vertical = 6.dp),
                        ) {
                            Text(entry.ip, fontWeight = FontWeight.Bold)
                            val seen = stringResource(
                                R.string.settings_public_ip_seen,
                                dateFormat.format(Date(entry.firstSeenMs)),
                                dateFormat.format(Date(entry.lastSeenMs)),
                            )
                            Text(
                                if (entry.ip == currentIp) "$seen · $nowText" else seen,
                                color = ApuBubbleMutedColor,
                            )
                        }
                        ApuSettingsDivider()
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
        },
    )
}
