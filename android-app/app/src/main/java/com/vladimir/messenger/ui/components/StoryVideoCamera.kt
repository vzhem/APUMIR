package com.vladimir.messenger.ui.components

import com.vladimir.messenger.ui.motion.scrollToItemWithMotion
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vladimir.messenger.R
import com.vladimir.messenger.data.story.StoryFaceBaker
import com.vladimir.messenger.data.story.StoryFaceFilter
import com.vladimir.messenger.data.story.StoryFaceFrame
import com.vladimir.messenger.data.story.StoryVideoDraft
import com.vladimir.messenger.data.story.StoryVideoFiles
import com.vladimir.messenger.data.story.StoryVideoRecorder
import com.vladimir.messenger.data.story.StoryEars
import com.vladimir.messenger.data.story.StoryEyes
import com.vladimir.messenger.data.story.StoryHair
import com.vladimir.messenger.data.story.StoryBeard
import com.vladimir.messenger.data.story.StoryBrows
import com.vladimir.messenger.data.story.StoryCheeks
import com.vladimir.messenger.data.story.StoryLips
import com.vladimir.messenger.data.story.StoryMustache
import com.vladimir.messenger.data.story.StoryWhiskers
import com.vladimir.messenger.data.story.StoryNose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val recordRed = Color(0xFFE5484D)

/** Какая часть лица сейчас выбирается в панели фильтров. */
private enum class FilterPart(@androidx.annotation.StringRes val labelRes: Int) {
    EARS(R.string.story_record_part_ears),
    NOSE(R.string.story_record_part_nose),
    EYES(R.string.story_record_part_eyes),
    LIPS(R.string.story_record_part_lips),
    BROWS(R.string.story_record_part_brows),
    WHISKERS(R.string.story_record_part_whiskers),
    CHEEKS(R.string.story_record_part_cheeks),
    HAIR(R.string.story_record_part_hair),
    BEARD(R.string.story_record_part_beard),
    MUSTACHE(R.string.story_record_part_mustache),
}

/**
 * Экран записи видеоистории: полноэкранное превью, кнопки поверх, большой затвор
 * с кольцом прогресса 60 секунд и AR-фильтры лица. Логика записи (пауза, звук,
 * разрешения, передача файла) та же, что и раньше; меняется только вид.
 *
 * Локальный владелец файла: вызывающий получает приватный исходник и обязан удалить его после редактирования.
 */
@Composable
internal fun StoryVideoCamera(
    circle: Boolean = false,
    onDismiss: () -> Unit,
    onRecorded: (StoryVideoFiles.Source) -> Unit,
    /** Потолок записи: видеоистория — 60 секунд, видеоаватар — 15. */
    maxDurationMs: Long = StoryVideoDraft.MAX_DURATION_MS,
    /** Подпись простоя: «Видеоистория · до 60 секунд» либо «Видеоаватар · до 15 секунд». */
    @androidx.annotation.StringRes titleRes: Int = R.string.story_record_title,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val recorded by rememberUpdatedState(onRecorded)
    var faceFrame by remember { mutableStateOf<StoryFaceFrame?>(null) }
    val session = remember(context, owner) { StoryVideoRecorder(context) { frame -> faceFrame = frame } }
    val preview = remember(context, owner) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    var cameraAllowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    // Звук включён по умолчанию: без дорожки в записи в истории не будет слышно звука.
    var audio by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var front by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var elapsed by remember { mutableStateOf(0L) }
    var error by remember { mutableStateOf<String?>(null) }
    var defaultDoneMessage by remember { mutableStateOf<Int?>(null) }
    var faceFilter by remember { mutableStateOf(StoryFaceFilter.NONE) }
    // Эффект голоса выбирается ДО записи и применяется к звуку готовой истории.
    var voiceEffect by remember { mutableStateOf(com.vladimir.messenger.data.voice.VoiceEffectPreferences.load(context)) }
    var showVoiceEffects by remember { mutableStateOf(false) }
    var storyBackground by remember {
        mutableStateOf(com.vladimir.messenger.data.background.VideoBackground.NONE)
    }
    var showBackgrounds by remember { mutableStateOf(false) }
    // Живой кадр с фоном для предпросмотра: фон виден сразу при выборе.
    var liveBackgroundFrame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var liveBackgroundStatus by remember { mutableStateOf<String?>(null) }
    // Прогресс наложения фильтра после остановки записи (0..1), null — не идёт.
    var processing by remember { mutableStateOf<Float?>(null) }
    var filterPart by remember { mutableStateOf(FilterPart.EARS) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraAllowed = it
        if (!it) error = context.getString(R.string.story_record_camera_denied)
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        audio = it
        if (!it) error = context.getString(R.string.story_record_mic_denied)
    }
    // Просим микрофон сразу при открытии экрана, если его ещё нет; отказ оставит запись без звука.
    LaunchedEffect(Unit) {
        if (!audio) {
            try {
                audioPermission.launch(Manifest.permission.RECORD_AUDIO)
            } catch (failure: Throwable) {
                // Запрос разрешения не должен ронять экран записи: без
                // микрофона запись продолжается без звука, причина видна на
                // экране. Падение при нажатии «Записать видео» 2026-11-06 было
                // мгновенным — каждый шаг открытия камеры теперь обязан
                // деградировать текстом, а не смертью процесса.
                Log.w("StoryVideoCamera", "Cannot request the microphone permission", failure)
                audio = false
                error = context.getString(R.string.story_record_mic_denied)
            }
        }
    }
    DisposableEffect(session, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                session.close()
                dismiss()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            session.close()
        }
    }
    LaunchedEffect(session, cameraAllowed, front) {
        ready = false
        hasTorch = false
        torch = false
        faceFrame = null
        if (cameraAllowed) {
            try {
                hasTorch = session.bind(owner, preview, front)
                ready = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                // Не только Exception: сбой инициализации CameraX/ML Kit
                // приходит как Error, и без этого перехвата он убивал бы
                // процесс при открытии камеры на любом телефоне.
                Log.w("StoryVideoCamera", "Cannot open the camera", failure)
                error = failure.message ?: context.getString(R.string.story_record_open_failed)
            }
        }
    }
    // Распознавание лица работает только при выбранном фильтре: без фильтра батарея не тратится.
    LaunchedEffect(ready, faceFilter.isActive) {
        session.setFaceTracking(ready && faceFilter.isActive)
        if (!faceFilter.isActive) faceFrame = null
    }
    LaunchedEffect(ready, torch) {
        if (ready) session.setTorch(torch && !front)
    }
    // Выбранный фон сразу включается в живой предпросмотр, как в KakaoTalk:
    // видно себя на фоне до записи и во время неё, а не вслепую.
    LaunchedEffect(storyBackground) {
        if (!storyBackground.isActive) {
            liveBackgroundFrame = null
            liveBackgroundStatus = null
        }
        session.setBackgroundPreview(
            if (storyBackground.isActive) storyBackground else null,
        ) { frame, reason ->
            liveBackgroundFrame = frame
            liveBackgroundStatus = reason
        }
    }

    fun startRecording() {
        recording = true
        paused = false
        elapsed = 0L
        error = null
        // Фильтр фиксируем на старте: смена во время записи не должна менять уже снятое видео.
        val filterForRecording = faceFilter
        val backgroundForRecording = storyBackground
        val voiceEffectForRecording = voiceEffect
        try {
            session.start(audio, maxDurationMs = maxDurationMs, onElapsed = { elapsed = it }, onFinished = { result ->
                recording = false
                stopping = true
                val file = result.getOrNull()
                if (file == null) {
                    stopping = false
                    error = result.exceptionOrNull()?.message ?: context.getString(R.string.story_record_failed)
                } else {
                    // Completion handler also runs if the scope was already cancelled.
                    var handedOff = false
                    var produced: File = file
                    scope.launch {
                        try {
                            // Сначала фон, потом фильтр лица; без них файл возвращается как есть.
                            val bgBaked = com.vladimir.messenger.data.story.StoryBackgroundBaker
                                .bake(context, file, backgroundForRecording) { processing = it * 0.5f }
                            bgBaked.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                            val afterBackground = bgBaked.file
                            val baked = StoryFaceBaker.bake(context, afterBackground, filterForRecording) {
                                processing = 0.5f + it * 0.5f
                            }
                            baked.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                            produced = baked.file
                            // Удаляем только промежуточные файлы и никогда — итог:
                            // когда фильтр лица не выбран, итог и есть файл после фона,
                            // и его удаление раньше ломало сохранение («файл не существует»).
                            listOf(file, afterBackground)
                                .distinct()
                                .filter { it != produced }
                                .forEach { it.delete() }
                            // Эффект голоса — финальный шаг по звуковой дорожке.
                            if (audio && voiceEffectForRecording != com.vladimir.messenger.data.voice.VoiceEffect.ORIGINAL) {
                                processing = 0.97f
                                val voiced = withContext(Dispatchers.IO) {
                                    com.vladimir.messenger.data.voice.VoiceEffectVideoProcessor.apply(produced, voiceEffectForRecording)
                                }
                                if (voiced != null && voiced != produced) {
                                    if (produced != file) produced.delete()
                                    produced = voiced
                                }
                            }
                            val source = withContext(Dispatchers.IO) {
                                try {
                                    StoryVideoFiles.inspect(produced)
                                } catch (broken: Exception) {
                                    // Обработанный файл оказался битым: история не должна
                                    // пропадать — сохраняем исходную запись без фона.
                                    if (produced == file) throw broken
                                    produced.delete()
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.story_record_processed_broken),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                    StoryVideoFiles.inspect(file)
                                }
                            }
                            recorded(source)
                            handedOff = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            // Обработка (фон, фильтр, эффект голоса) — медиа-код:
                            // любая ошибка показывается текстом, но не роняет
                            // приложение после уже снятого видео.
                            Log.w("StoryVideoCamera", "Cannot process the recorded video", failure)
                            error = failure.message ?: context.getString(R.string.story_record_read_failed)
                        } finally {
                            stopping = false
                            processing = null
                        }
                    }.invokeOnCompletion {
                        if (!handedOff) {
                            file.delete()
                            if (produced != file) produced.delete()
                        }
                    }
                }
            })
        } catch (failure: Throwable) {
            // Error уровня инициализации записи тоже не должен убивать экран:
            // человек видит причину и может повторить запись.
            Log.w("StoryVideoCamera", "Cannot start recording", failure)
            recording = false
            error = failure.message ?: context.getString(R.string.story_record_start_failed)
        }
    }

    Dialog(onDismissRequest = { session.close(); dismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val dialogView = LocalView.current
        SideEffect {
            val window = (dialogView.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
        val mirrored = front
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (cameraAllowed) {
                StoryVideoFrame(circle, Modifier.fillMaxSize()) {
                    AndroidView(factory = { preview }, update = {
                        applyStoryVideoShape(it, circle)
                        it.scaleType = PreviewView.ScaleType.FILL_CENTER
                    }, modifier = Modifier.fillMaxSize())
                    if (storyBackground.isActive) {
                        liveBackgroundFrame?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(if (mirrored) Modifier.graphicsLayer { scaleX = -1f } else Modifier),
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                    StoryFaceOverlay(faceFrame, faceFilter, mirrored = mirrored, modifier = Modifier.fillMaxSize())
                }
            } else {
                Column(Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.story_record_camera_off), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    ApuPremiumButton(label = stringResource(R.string.story_record_allow_camera), onClick = {
                        cameraPermission.launch(Manifest.permission.CAMERA)
                    })
                }
            }

            // Верхняя панель: закрыть, таймер, фонарик и переключение камеры.
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoryCameraIconButton(Icons.Default.Close, stringResource(R.string.action_close), enabled = !stopping) {
                    session.close(); dismiss()
                }
                Spacer(Modifier.weight(1f))
                StoryTimerPill(elapsedMs = elapsed, recording = recording, paused = paused, totalMs = maxDurationMs)
                Spacer(Modifier.weight(1f))
                if (hasTorch && !front) {
                    StoryCameraIconButton(
                        if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        if (torch) stringResource(R.string.story_record_torch_off) else stringResource(R.string.story_record_torch_on),
                        enabled = ready && !stopping,
                        active = torch,
                    ) { torch = !torch }
                    Spacer(Modifier.width(8.dp))
                }
                StoryCameraIconButton(Icons.Default.Cameraswitch, stringResource(R.string.story_camera_switch),
                    enabled = cameraAllowed && !recording && !stopping) {
                    front = !front
                    error = null
                }
            }

            error?.let { message ->
                Text(
                    message,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 64.dp, start = 24.dp, end = 24.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }

            if (storyBackground.isActive && liveBackgroundStatus != null) {
                Text(
                    stringResource(R.string.story_record_background_failed, liveBackgroundStatus.orEmpty()),
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 112.dp, start = 24.dp, end = 24.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }

            if (showVoiceEffects) {
                com.vladimir.messenger.ui.components.VoiceEffectPickerDialog(
                    selected = voiceEffect,
                    onSelected = {
                        voiceEffect = it
                        com.vladimir.messenger.data.voice.VoiceEffectPreferences.save(context, it)
                    },
                    onDismiss = { showVoiceEffects = false },
                )
            }

            // Нижняя панель: фильтры, затвор и подписи. Фон — мягкий градиент, без плашки.
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))))
                    .navigationBarsPadding()
                    .padding(top = 40.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (cameraAllowed && !recording && !stopping) {
                    if (ready && !session.faceTrackingAvailable) {
                        Text(stringResource(R.string.story_record_face_filters_unavailable),
                            color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
                    } else {
                        StoryBackgroundPicker(
                            selected = storyBackground,
                            expanded = showBackgrounds,
                            onToggle = { showBackgrounds = !showBackgrounds },
                            onSelect = {
                                val returningToDefault = it == com.vladimir.messenger.data.background.VideoBackground.NONE &&
                                    storyBackground != it
                                storyBackground = it
                                if (returningToDefault) {
                                    defaultDoneMessage = R.string.story_background_default_done_body
                                }
                            },
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StoryCameraIconButton(
                                Icons.Filled.GraphicEq,
                                stringResource(R.string.voice_effect_title),
                                active = voiceEffect != com.vladimir.messenger.data.voice.VoiceEffect.ORIGINAL,
                            ) { showVoiceEffects = true }
                            Text(
                                if (voiceEffect == com.vladimir.messenger.data.voice.VoiceEffect.ORIGINAL) stringResource(R.string.story_record_voice_normal)
                                else stringResource(R.string.story_record_voice_named, stringResource(voiceEffect.labelRes)),
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        StoryFilterPicker(
                            filter = faceFilter,
                            part = filterPart,
                            onPart = { filterPart = it },
                            onFilter = {
                                val returningToDefault = it == StoryFaceFilter.NONE && faceFilter != it
                                faceFilter = it
                                if (returningToDefault) {
                                    defaultDoneMessage = R.string.story_filter_default_done_body
                                }
                            },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    // Слева: пауза во время записи, иначе переключатель звука.
                    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        if (recording) {
                            StoryCameraIconButton(
                                if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                if (paused) stringResource(R.string.story_record_resume) else stringResource(R.string.story_record_pause),
                                enabled = !stopping,
                            ) {
                                if (paused) session.resume() else session.pause()
                                paused = !paused
                            }
                        } else {
                            StoryCameraIconButton(
                                if (audio) Icons.Default.Mic else Icons.Default.MicOff,
                                if (audio) stringResource(R.string.story_record_sound_on) else stringResource(R.string.story_record_sound_off),
                                enabled = !recording && !stopping,
                                active = audio,
                            ) {
                                if (audio) {
                                    audio = false
                                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    audio = true
                                } else {
                                    audioPermission.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        }
                    }
                    StoryShutterButton(
                        progress = (elapsed / maxDurationMs.toFloat()).coerceIn(0f, 1f),
                        recording = recording,
                        enabled = if (recording) !stopping else ready && !stopping,
                        onClick = {
                            if (recording) {
                                stopping = true
                                session.stop()
                            } else {
                                startRecording()
                            }
                        },
                    )
                    // Справа — пустое место того же размера, чтобы затвор стоял точно по центру.
                    Box(Modifier.size(52.dp))
                }
                Text(
                    when {
                        stopping -> processing?.let { stringResource(R.string.story_record_applying_filter, (it * 100).toInt()) } ?: stringResource(R.string.story_record_saving)
                        recording -> if (paused) stringResource(R.string.story_record_paused_hint) else stringResource(R.string.story_record_finish_hint)
                        !ready && cameraAllowed -> stringResource(R.string.story_record_preparing)
                        else -> stringResource(titleRes)
                    },
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelLarge,
                )
                if (!recording && !stopping) {
                    Text(
                        stringResource(R.string.action_cancel),
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { session.close(); dismiss() }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
    defaultDoneMessage?.let { messageRes ->
        ApuPremiumNoticeDialog(
            title = stringResource(R.string.story_default_done_title),
            message = stringResource(messageRes),
            onDismiss = { defaultDoneMessage = null },
            icon = Icons.Default.CheckCircle,
        )
    }
}

@Composable
private fun StoryCameraIconButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (active) ApuGold else Color.Black.copy(alpha = 0.42f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = when {
                active -> ApuGoldInk
                enabled -> Color.White
                else -> Color.White.copy(alpha = 0.4f)
            },
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun StoryTimerPill(
    elapsedMs: Long,
    recording: Boolean,
    paused: Boolean,
    totalMs: Long = StoryVideoDraft.MAX_DURATION_MS,
) {
    val seconds = (elapsedMs / 1000L).coerceAtLeast(0L)
    val totalSeconds = (totalMs / 1000L).coerceAtLeast(1L)
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.42f))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recording) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (paused) ApuGold else recordRed))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            "%d:%02d / %d:%02d".format(seconds / 60, seconds % 60, totalSeconds / 60, totalSeconds % 60) +
                if (paused) stringResource(R.string.story_record_paused_suffix) else "",
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** Большой затвор: кольцо прогресса до потолка записи и квадрат «стоп» во время неё. */
@Composable
private fun StoryShutterButton(progress: Float, recording: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(84.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 4.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = Color.White.copy(alpha = 0.35f), startAngle = -90f, sweepAngle = 360f, useCenter = false,
                topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke),
            )
            if (progress > 0f) {
                drawArc(
                    color = ApuGold, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false,
                    topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        val inner = if (recording) 30.dp else 66.dp
        Box(
            Modifier
                .size(inner)
                .clip(if (recording) RoundedCornerShape(8.dp) else CircleShape)
                .background(
                    when {
                        recording -> recordRed
                        enabled -> Color.White
                        else -> Color.White.copy(alpha = 0.45f)
                    },
                ),
        )
    }
}

private data class FilterOption(val label: String, val selected: Boolean, val onSelect: () -> Unit)

@Composable
private fun StoryFilterPicker(
    filter: StoryFaceFilter,
    part: FilterPart,
    onPart: (FilterPart) -> Unit,
    onFilter: (StoryFaceFilter) -> Unit,
) {
    val options: List<FilterOption> = when (part) {
        FilterPart.EARS -> StoryEars.entries.map { value ->
            FilterOption(value.label, filter.ears == value) { onFilter(filter.copy(ears = value)) }
        }
        FilterPart.NOSE -> StoryNose.entries.map { value ->
            FilterOption(value.label, filter.nose == value) { onFilter(filter.copy(nose = value)) }
        }
        FilterPart.EYES -> StoryEyes.entries.map { value ->
            FilterOption(value.label, filter.eyes == value) { onFilter(filter.copy(eyes = value)) }
        }
        FilterPart.LIPS -> StoryLips.entries.map { value ->
            FilterOption(value.label, filter.lips == value) { onFilter(filter.copy(lips = value)) }
        }
        FilterPart.BROWS -> StoryBrows.entries.map { value ->
            FilterOption(value.label, filter.brows == value) { onFilter(filter.copy(brows = value)) }
        }
        FilterPart.WHISKERS -> StoryWhiskers.entries.map { value ->
            FilterOption(value.label, filter.whiskers == value) { onFilter(filter.copy(whiskers = value)) }
        }
        FilterPart.CHEEKS -> StoryCheeks.entries.map { value ->
            FilterOption(value.label, filter.cheeks == value) { onFilter(filter.copy(cheeks = value)) }
        }
        FilterPart.HAIR -> StoryHair.entries.map { value ->
            FilterOption(value.label, filter.hair == value) { onFilter(filter.copy(hair = value)) }
        }
        FilterPart.BEARD -> StoryBeard.entries.map { value ->
            FilterOption(value.label, filter.beard == value) { onFilter(filter.copy(beard = value)) }
        }
        FilterPart.MUSTACHE -> StoryMustache.entries.map { value ->
            FilterOption(value.label, filter.mustache == value) { onFilter(filter.copy(mustache = value)) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Частей много, ряд прокручивается. Выбранная часть всегда в поле зрения.
        val partsState = rememberLazyListState()
        LaunchedEffect(part) { partsState.scrollToItemWithMotion(FilterPart.entries.indexOf(part)) }
        LazyRow(
            state = partsState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            // Быстрый сброс: все части в «Без» одним нажатием.
            item {
                ApuPremiumChip(label = stringResource(R.string.story_record_no_filters), selected = !filter.isActive, onClick = { onFilter(StoryFaceFilter.NONE) })
            }
            items(FilterPart.entries) { entry ->
                ApuPremiumChip(label = stringResource(entry.labelRes), selected = part == entry, onClick = { onPart(entry) })
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            items(options) { option ->
                ApuPremiumChip(label = option.label, selected = option.selected, onClick = option.onSelect)
            }
        }
    }
}


@Composable
private fun StoryBackgroundPicker(
    selected: com.vladimir.messenger.data.background.VideoBackground,
    expanded: Boolean,
    onToggle: () -> Unit,
    onSelect: (com.vladimir.messenger.data.background.VideoBackground) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            item {
                ApuPremiumChip(
                    label = stringResource(R.string.story_record_background_prefix, stringResource(selected.labelRes)),
                    selected = selected.isActive,
                    onClick = onToggle,
                )
            }
            if (expanded) {
                items(com.vladimir.messenger.data.background.VideoBackground.pickerEntries) { entry ->
                    ApuPremiumChip(
                        label = stringResource(entry.labelRes),
                        selected = entry == selected,
                        onClick = { onSelect(entry) },
                    )
                }
            }
        }
        if (selected.isActive) {
            Text(
                stringResource(R.string.story_record_background_live_hint),
                color = Color.White.copy(alpha = 0.8f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}
