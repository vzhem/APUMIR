package com.vladimir.messenger.ui.screens.feedback

import com.vladimir.messenger.ui.components.ApuBackButton

import com.vladimir.messenger.ui.components.ApuBubbleField
import com.vladimir.messenger.ui.components.ApuSettingsCard
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.BuildConfig
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuPremiumCheckbox
import com.vladimir.messenger.ui.components.ApuPremiumContentButton
import com.vladimir.messenger.ui.components.ApuSettingsHeader
import com.vladimir.messenger.ui.components.ChatWallpaper
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import com.vladimir.messenger.ui.components.swipeBack
import com.vladimir.messenger.util.FeedbackMail
import java.io.File
import kotlinx.coroutines.launch

/**
 * «Написать разработчику»: описание, логи и выбранные фотографии или видео;
 * письмо открывается в
 * почтовом приложении.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var attachLogs by rememberSaveable { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    // Скриншоты храним путями к копиям в кэше, чтобы они переживали поворот экрана.
    val shotsSaver = listSaver<SnapshotStateList<File>, String>(
        save = { list -> list.map { it.path } },
        restore = { paths -> paths.map { File(it) }.toMutableStateList() },
    )
    val shots = rememberSaveable(saver = shotsSaver) { mutableStateListOf<File>() }

    val pickShots = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(FeedbackMail.MAX_ATTACHMENTS)) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                val room = (FeedbackMail.MAX_ATTACHMENTS - shots.size).coerceAtLeast(0)
                var remaining = (FeedbackMail.MAX_MEDIA_BYTES - shots.sumOf { it.length() }).coerceAtLeast(0L)
                var failed = uris.size > room
                for (uri in uris.take(room)) {
                    val copied = FeedbackMail.copyMedia(context, uri, remaining)
                    if (copied == null) failed = true else {
                        shots.add(copied)
                        remaining -= copied.length()
                    }
                }
                if (failed) {
                    Toast.makeText(context, context.getString(R.string.feedback_shot_failed), Toast.LENGTH_LONG).show()
                }
            } finally {
                busy = false
            }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .swipeBack(onBack = onBackClick),
    ) {
        ChatWallpaper()
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                    title = { ApuSettingsHeader(stringResource(R.string.feedback_title)) },
                    navigationIcon = { ApuBackButton(onClick = onBackClick) },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ApuSettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    stringResource(R.string.feedback_intro),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(R.string.feedback_to, FeedbackMail.EMAIL),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ApuBubbleField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.feedback_text_label)) },
                    placeholder = { Text(stringResource(R.string.feedback_text_hint)) },
                    minLines = 6,
                )

                    }
                }
                ApuSettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    stringResource(R.string.feedback_shots_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(R.string.feedback_shots_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.feedback_selected_count, shots.size, FeedbackMail.MAX_ATTACHMENTS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                shots.forEachIndexed { index, file ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(
                                if (file.name.startsWith("apu-video-")) R.string.feedback_video_item else R.string.feedback_photo_item,
                                index + 1,
                                Formatter.formatShortFileSize(context, file.length()),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            enabled = !busy,
                            onClick = {
                                shots.remove(file)
                                file.delete()
                            },
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.feedback_shot_remove))
                        }
                    }
                }
                ApuPremiumContentButton(
                    onClick = { pickShots.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    style = DiagnosticsActionStyle.GLASS,
                    enabled = !busy && shots.size < FeedbackMail.MAX_ATTACHMENTS,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.feedback_add_shots))
                }
                    }
                }
                ApuSettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { attachLogs = !attachLogs }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ApuPremiumCheckbox(checked = attachLogs, onCheckedChange = { attachLogs = it })
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.feedback_attach),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text(
                    stringResource(R.string.feedback_attach_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                ApuPremiumContentButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            val files = mutableListOf<File>()
                            files += shots
                            if (attachLogs) {
                                val logs = FeedbackMail.writeLogs(context)
                                if (logs != null) {
                                    files += logs
                                } else {
                                    busy = false
                                    Toast.makeText(context, context.getString(R.string.feedback_logs_failed), Toast.LENGTH_LONG).show()
                                    return@launch
                                }
                            }
                            busy = false
                            val subject = context.getString(R.string.feedback_subject, BuildConfig.VERSION_NAME)
                            val body = buildString {
                                append(text.trim())
                                append("\n\n")
                                append(
                                    context.getString(
                                        R.string.feedback_body_meta,
                                        BuildConfig.VERSION_NAME,
                                        Build.VERSION.RELEASE,
                                        "${Build.MANUFACTURER} ${Build.MODEL}",
                                    ),
                                )
                            }
                            if (!FeedbackMail.send(context, subject, body, files)) {
                                Toast.makeText(context, context.getString(R.string.feedback_no_mail), Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    style = DiagnosticsActionStyle.PRIMARY,
                    enabled = text.isNotBlank() && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(if (busy) R.string.feedback_collecting else R.string.feedback_send),
                    )
                }
                    }
                }
            }
        }
    }
}
