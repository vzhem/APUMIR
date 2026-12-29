package com.vladimir.messenger.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.Manifest
import android.content.pm.PackageManager
import com.vladimir.messenger.R
import com.vladimir.messenger.data.voice.VoiceEffect
import com.vladimir.messenger.data.voice.VoiceEffectFileProcessor
import com.vladimir.messenger.data.voice.VoiceEffectPreferences
import com.vladimir.messenger.data.voice.VoiceRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import android.media.MediaPlayer
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope

/** Состояние записи голоса: идёт ли запись, сколько секунд, старт/стоп, отмена. */
class VoiceRecordController(
    val recording: Boolean,
    /** Запись на паузе: таймер стоит, файл позже продолжится (тап-режим). */
    val paused: Boolean = false,
    val togglePause: () -> Unit = {},
    val seconds: Int,
    val toggle: () -> Unit,
    val cancel: () -> Unit,
    /** Выбранный эффект изменения голоса (применится ко всей записи). */
    val effect: VoiceEffect = VoiceEffect.ORIGINAL,
    /** Идёт обработка записи эффектом перед отправкой. */
    val processing: Boolean = false,
    val selectEffect: (VoiceEffect) -> Unit = {},
    val startHold: () -> Unit = {},
    val stopHold: () -> Unit = {},
    val previewUri: Uri? = null,
    val sendPreview: () -> Unit = {},
    val discardPreview: () -> Unit = {},
)

/**
 * Запись голоса для экранов с полем ввода. По остановке файл с волной в имени
 * отдаётся через [onReady] как content:// URI (тот же путь, что у любого файла).
 * Запрашивает доступ к микрофону при первом нажатии.
 */
@Composable
fun rememberVoiceRecorder(onReady: (Uri) -> Unit): VoiceRecordController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = remember { VoiceRecorder(context) }
    var recording by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(0) }
    var effect by remember { mutableStateOf(VoiceEffectPreferences.load(context)) }
    var processing by remember { mutableStateOf(false) }
    var holdActive by remember { mutableStateOf(false) }
    var permissionStartRequested by remember { mutableStateOf(false) }
    var previewUri by remember { mutableStateOf<Uri?>(null) }
    var previewFile by remember { mutableStateOf<File?>(null) }

    fun selectEffect(newEffect: VoiceEffect) {
        effect = newEffect
        VoiceEffectPreferences.save(context, newEffect)
    }
    val readyCallback by rememberUpdatedState(onReady)

    LaunchedEffect(recording) {
        if (recording) {
            seconds = 0
            paused = false
        }
    }
    // Таймер идёт только когда идёт сама запись: на паузе секунды не тикают.
    LaunchedEffect(recording, paused) {
        while (recording && !paused) {
            delay(1000)
            seconds++
        }
    }

    fun togglePauseRecording() {
        if (!recording) return
        if (paused) {
            if (recorder.resume()) paused = false
        } else if (recorder.pause()) {
            paused = true
        }
    }
    DisposableEffect(recorder) {
        onDispose { recorder.cancel() }
    }

    fun stopAndSend() {
        recording = false
        paused = false
        val result = recorder.stop() ?: return
        val chosen = effect
        if (chosen == VoiceEffect.ORIGINAL) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", result.file)
            readyCallback(uri)
            return
        }
        // Эффект применяется ко всей записи; если обработка не удалась,
        // отправляем оригинал, а не теряем сообщение.
        processing = true
        scope.launch {
            val processed = withContext(Dispatchers.IO) {
                runCatching { VoiceEffectFileProcessor.process(result.file, chosen) }.getOrNull()
            }
            processing = false
            val file = processed?.file ?: result.file
            if (processed != null) runCatching { result.file.delete() }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            readyCallback(uri)
        }
    }
    fun cancelRecording() {
        holdActive = false
        permissionStartRequested = false
        recording = false
        paused = false
        recorder.cancel()
    }
    fun showPreview(file: File) {
        previewFile?.takeIf { it != file }?.delete()
        previewFile = file
        previewUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    fun stopToPreview() {
        holdActive = false
        if (!recording) return
        recording = false
        paused = false
        val result = recorder.stop() ?: return
        val chosen = effect
        if (chosen == VoiceEffect.ORIGINAL) {
            showPreview(result.file)
        } else {
            processing = true
            scope.launch {
                val processed = withContext(Dispatchers.IO) {
                    runCatching { VoiceEffectFileProcessor.process(result.file, chosen) }.getOrNull()
                }
                processing = false
                val file = processed?.file ?: result.file
                if (processed != null) runCatching { result.file.delete() }
                showPreview(file)
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val shouldStart = holdActive || permissionStartRequested
        permissionStartRequested = false
        if (granted && shouldStart && recorder.start(scope)) recording = true
    }
    fun startRecording() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            permissionStartRequested = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
        } else if (recorder.start(scope)) {
            recording = true
        }
    }

    return VoiceRecordController(
        recording = recording,
        paused = paused,
        togglePause = ::togglePauseRecording,
        seconds = seconds,
        toggle = { if (recording) stopAndSend() else startRecording() },
        cancel = { cancelRecording() },
        effect = effect,
        processing = processing,
        selectEffect = ::selectEffect,
        startHold = {
            holdActive = true
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) {
                if (recorder.start(scope)) recording = true
            } else {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        stopHold = ::stopToPreview,
        previewUri = previewUri,
        sendPreview = {
            previewUri?.let(readyCallback)
            previewUri = null
            previewFile = null
        },
        discardPreview = {
            previewFile?.delete()
            previewFile = null
            previewUri = null
        },
    )
}

/** Полоса во время записи: красная точка, время, «Отмена» и «Отправить». */
@Composable
fun VoiceRecordBar(
    controller: VoiceRecordController,
    modifier: Modifier = Modifier,
    stopToPreview: Boolean = false,
    showEffectAction: Boolean = true,
    showPause: Boolean = true,
) {
    if (controller.processing) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ApuPremiumSpinner(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.voice_effect_processing),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    var showEffectPicker by remember { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth()) {
        // Кнопки — в две строки (задача 54, скриншот владельца): в одну
        // «Отмена» + «Пауза/Продолжить» + «Отправить» на узком экране не
        // влезали, и «Отправить» обрезалась до «Отп…». Верхняя строка —
        // точка, время и отмена; нижняя — пауза слева, отправить справа.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(8.dp).background(
                    if (controller.paused) Color(0xFF9AA3AF) else Color(0xFFE5484D),
                    CircleShape,
                )
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.voice_recording) + " " + formatVoiceTime(controller.seconds),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            ApuTextAction(label = stringResource(R.string.voice_cancel), onClick = controller.cancel)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showPause) {
                ApuTextAction(
                    label = stringResource(
                        if (controller.paused) R.string.voice_resume else R.string.voice_pause
                    ),
                    onClick = controller.togglePause,
                )
            }
            Spacer(Modifier.weight(1f))
            ApuTextAction(
                label = stringResource(if (stopToPreview) R.string.voice_finish_recording else R.string.voice_stop),
                onClick = if (stopToPreview) controller.stopHold else controller.toggle,
            )
        }
        if (showEffectAction) {
            // Эффект можно сменить прямо во время записи: он применится ко всей
            // записи целиком после остановки.
            ApuTextAction(
                label = stringResource(
                    R.string.voice_effect_button,
                    controller.effect.symbol + " " + stringResource(controller.effect.labelRes),
                ),
                onClick = { showEffectPicker = true },
            )
        }
    }
    if (showEffectAction && showEffectPicker) {
        VoiceEffectPickerDialog(
            selected = controller.effect,
            onSelected = controller.selectEffect,
            onDismiss = { showEffectPicker = false },
        )
    }
}


/** Idle menu opened by a tap; it never starts microphone capture. */
@Composable
fun VoiceRecordMenu(
    controller: VoiceRecordController,
    onDismiss: () -> Unit,
    onPickEffect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(R.string.voice_hold_to_record),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ApuTextAction(
                label = stringResource(
                    R.string.voice_effect_button,
                    controller.effect.symbol + " " + stringResource(controller.effect.labelRes),
                ),
                onClick = onPickEffect,
            )
            Spacer(Modifier.weight(1f))
            ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
        }
    }
}

/** Локальный предпросмотр голосовой записи перед явной отправкой. */
@Composable
fun VoicePreviewBar(controller: VoiceRecordController, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val uri = controller.previewUri ?: return
    var player by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(uri) { mutableStateOf(false) }

    val latestPlayer by rememberUpdatedState(player)
    DisposableEffect(uri) {
        onDispose {
            latestPlayer?.release()
            player = null
            playing = false
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                val current = player
                if (current?.isPlaying == true) {
                    current.pause()
                    playing = false
                } else {
                    runCatching {
                        val playback = current ?: MediaPlayer().apply {
                            setDataSource(context, uri)
                            setOnCompletionListener {
                                playing = false
                                it.seekTo(0)
                            }
                            prepare()
                        }.also { player = it }
                        playback.start()
                        playing = true
                    }
                }
            },
        ) {
            Icon(
                imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (playing) R.string.voice_pause else R.string.voice_play),
            )
        }
        Text(
            text = stringResource(R.string.voice_preview),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = controller.discardPreview) {
            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.voice_cancel))
        }
        IconButton(onClick = controller.sendPreview) {
            Icon(Icons.Filled.Send, contentDescription = stringResource(R.string.voice_stop))
        }
    }
}

/** Group voice workflow: tap menu, hold recording, release preview. */
@Composable
fun GroupVoiceMessageControls(
    controller: VoiceRecordController,
    menuVisible: Boolean,
    onMenuDismiss: () -> Unit,
    onPickEffect: () -> Unit,
) {
    if (menuVisible && !controller.recording && !controller.processing && controller.previewUri == null) {
        VoiceRecordMenu(controller, onMenuDismiss, onPickEffect)
    }
    if (controller.recording || controller.processing) {
        // Групповая запись идёт удержанием: палец занят микрофоном, пауза там
        // не нужна — она есть в тап-режиме личных чатов и каналов.
        VoiceRecordBar(controller, stopToPreview = true, showEffectAction = false, showPause = false)
    } else if (controller.previewUri != null) {
        VoicePreviewBar(controller)
    }
}
