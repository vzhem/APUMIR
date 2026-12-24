package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.R
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.data.voice.VoiceDictation
import com.vladimir.messenger.ui.components.ApuPremiumSpinner
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.apuBubbleSurface
import com.vladimir.messenger.ui.components.apuPremiumGloss
import com.vladimir.messenger.ui.components.apuPremiumLift
import com.vladimir.messenger.ui.components.apuPremiumThread
import com.vladimir.messenger.ui.components.apuGoldBrush
import com.vladimir.messenger.ui.components.ApuGold
import com.vladimir.messenger.ui.components.ApuGoldDeep
import com.vladimir.messenger.ui.components.ApuGoldInk

/**
 * Панель ввода личного чата: поле, скрепка, голос, GIF, метка, опрос и отправка.
 *
 * Вынесена из `ChatDetailScreen.kt` при добавлении опросов (р252): экран
 * упёрся в потолок god-файлов, а панель — самостоятельный кусок без состояния
 * переписки. Поведение прежнее: при наборе кнопки уходят над полем, «Отправить»
 * остаётся под ним, `contentReceiver` (вставка картинок) живёт здесь же.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun MessageInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendChoice: (com.vladimir.messenger.ui.components.SendChoice) -> Unit = {},
    onVoiceReady: (android.net.Uri) -> Unit = {},
    onVoiceLocked: () -> Unit = {},   // ранг: голосовые ещё закрыты
    onVideoNoteClick: () -> Unit = {},
    onVideoNoteLocked: () -> Unit = {},
    scheduled: List<com.vladimir.messenger.data.schedule.ScheduledSendStore.Item> = emptyList(),
    onCancelScheduled: (String) -> Unit = {},
    replyAuthor: String? = null,
    replyText: String = "",
    onClearReply: () -> Unit = {},
    isSending: Boolean,
    /** р241: переписка с собственным узлом - отправлять здесь нечего. */
    isSelfChat: Boolean = false,
    /**
     * От собеседника приходят невскрываемые конверты (у него прежняя копия
     * нашего ключа). Плашка объясняет это словами и даёт кнопку «отдать ключ».
     */
    keyDesync: Boolean = false,
    onKeyDesyncAction: () -> Unit = {},
    onAttach: () -> Unit = {},
    isPreparingFile: Boolean = false,
    canAttach: Boolean = true,
    onPastedMedia: (android.net.Uri) -> Unit = {},
    onPasteLocked: () -> Unit = {},
    onGifClick: () -> Unit = {},
    /** «Поделиться координатами»: кнопка метки рядом со скрепкой. */
    onLocationClick: () -> Unit = {},
    /** Координаты определяются прямо сейчас - на кнопке крутится спиннер. */
    isLocating: Boolean = false,
    /** р252: опрос в личном чате (ранг 3). null - кнопки нет (сам с собой). */
    onCreatePoll: (() -> Unit)? = null,
    /** Возможность закрыта рангом: кнопка видна, но объясняет причину. */
    canCreatePoll: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // Раунд 42: новый BasicTextField(state) - только он проводит картинки со
    // стикер-клавиатуры в contentReceiver. Старый TextField их не принимал, и
    // система показывала тост «Приложение не поддерживает вставку изображений».
    val inputState = rememberTextFieldState(text)
    LaunchedEffect(text) {
        if (inputState.text.toString() != text) {
            inputState.edit { replace(0, length, text) }
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { inputState.text.toString() }.collect { onTextChange(it) }
    }
    // Диктовка текста для VIP — владелец 2026-12-24: «добавить функцию для
    // ВИП пользователей чтобы они могли как в телеграм говорить в микрофон и
    // текст набирался бы сам в сообщение». VIP-статус — тот же, что даёт
    // кольцо и знак у имени: ранг по приглашённым.
    val appContext = LocalContext.current.applicationContext
    var isVip by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        isVip = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                com.vladimir.messenger.data.rank.PeerRankStore.isVipRank(
                    com.vladimir.messenger.data.referral.ReferralRankStore.qualifiedDirectCount(appContext),
                )
            }.getOrDefault(false)
        }
    }
    val dictationState by com.vladimir.messenger.data.voice.VoiceDictation.state.collectAsStateWithLifecycle()
    var dictationPrefix by remember { mutableStateOf("") }
    // Уход из чата посреди диктовки останавливает микрофон честно.
    DisposableEffect(Unit) {
        onDispose { VoiceDictation.stop() }
    }
    // Раунд 45: подложка панели следует теме (светлая/тёмная) и полупрозрачна -
    // обои (фирменные или свои) проходят сквозь неё. Белые пузыри скрепки,
    // поля и стрелки читаются на любом фоне.
    // Раунд 266: фирменный пузырь панели ввода - светлая полупрозрачная
    // подложка с золотой рамкой вместо серого «квадрата» на обоях.
    // Раунд 149: imePadding - панель поднимается над клавиатурой.
    // Владелец 2026-10-07: «Доделывай все разделы с новым стилем».
    // Панель ввода — та же премиальная поверхность, что строки списков,
    // «Избранное» и диалоги: подъём, единая подложка, золотая нить по кромке,
    // блеск ПОД текстом (поле и подписи остаются чёткими). Облачка самих
    // сообщений не трогаем — так решил владелец, у них свой фирменный пузырь.
    Column(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 8.dp)
            .apuPremiumLift(6.dp)
            .apuBubbleSurface()
            .apuPremiumThread(inset = 16.dp)
            .apuPremiumGloss(intensity = 0.45f, topFraction = 0.55f)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        if (!replyAuthor.isNullOrBlank()) {
            com.vladimir.messenger.ui.components.MessageReplyStrip(
                author = replyAuthor,
                text = replyText,
                onClear = onClearReply,
            )
        }
        // Вложения и дополнительные действия находятся в верхней строке;
        // поле и одна сменная кнопка записи/отправки собраны в нижней.
        val voice = com.vladimir.messenger.ui.components.rememberVoiceRecorder(onVoiceReady)
        var showSendOptions by remember { mutableStateOf(false) }
        var showVoiceEffectPicker by remember { mutableStateOf(false) }
        var inputFocused by remember { mutableStateOf(false) }
        Column {
            if (inputFocused) {
                Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White)
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                        RoundedCornerShape(14.dp),
                    ),
            ) {
            IconButton(
                onClick = onAttach,
                enabled = !isPreparingFile && !isSending,
                modifier = Modifier.size(48.dp),
            ) {
                if (isPreparingFile) {
                    ApuPremiumSpinner(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = if (canAttach) {
                            stringResource(R.string.chat_attach_file)
                        } else {
                            stringResource(R.string.chat_attach_rank_hint)
                        },
                        tint = if (canAttach) {
                            Color(0xFF5A6472)
                        } else {
                            Color(0xFF9AA3AF)
                        },
                    )
                }
            }
            }

            // Каталог GIF (v11.74.15): ОТДЕЛЬНАЯ кнопка рядом со скрепкой,
            // те же права, что у вложений. Раньше кнопка была вложена внутрь
            // IconButton скрепки и накладывалась на неё.
                ApuTextAction(
                    label = "GIF",
                    onClick = onGifClick,
                    enabled = !isPreparingFile && !isSending && canAttach,
                )
                IconButton(
                    onClick = onLocationClick,
                    enabled = !isPreparingFile && !isSending,
                    modifier = Modifier.size(48.dp),
                ) {
                    if (isLocating) {
                        ApuPremiumSpinner(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            Icons.Default.Place,
                            contentDescription = stringResource(R.string.chat_share_location),
                            tint = Color(0xFF5A6472),
                        )
                    }
                }
                // р252: опрос - кнопка рядом с меткой. До третьего ранга она
                // остаётся на месте и объясняет, чего не хватает.
                onCreatePoll?.let { createPoll ->
                    IconButton(
                        onClick = createPoll,
                        enabled = !isPreparingFile && !isSending,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Default.BarChart,
                            contentDescription = stringResource(R.string.poll_new_title),
                            tint = if (canCreatePoll) Color(0xFF5A6472) else Color(0xFF9AA3AF),
                        )
                    }
                }
                IconButton(
                    onClick = { showVoiceEffectPicker = true },
                    enabled = !isSending && !isSelfChat,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Filled.GraphicEq,
                        contentDescription = stringResource(R.string.voice_effect_title),
                        tint = if (voice.effect == com.vladimir.messenger.data.voice.VoiceEffect.ORIGINAL) Color(0xFF5A6472) else ApuGoldDeep,
                    )
                }
                IconButton(
                    onClick = { showSendOptions = true },
                    enabled = inputState.text.isNotBlank() && !isSending && !isSelfChat,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Filled.Schedule,
                        contentDescription = stringResource(R.string.schedule_send_action),
                        tint = if (inputState.text.isNotBlank() && !isSending && !isSelfChat) Color(0xFF5A6472) else Color(0xFF9AA3AF),
                    )
                }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                state     = inputState,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = Color(0xFF1E2430),
                ),
                cursorBrush = SolidColor(Color(0xFF1E2430)),
                decorator   = object : TextFieldDecorator {
                    @Composable
                    override fun Decoration(content: @Composable () -> Unit) {
                        Box(
                            modifier = Modifier
                                .apuBubbleSurface(color = Color.White)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            if (inputState.text.isEmpty()) {
                                Text(
                                    stringResource(R.string.chat_input_placeholder),
                                    color = Color(0xFF5A6472),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                            content()
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { inputFocused = it.isFocused }
                    // Раунд 41: стикеры/картинки/гифки с клавиатуры (Gboard и
                    // др.) вставляются прямо в поле. Раньше система писала
                    // «приложение не поддерживает вставку изображений».
                    // Вложения открываются с ранга «Круг друзей» (3) - тем же
                    // правилом, что и кнопка скрепки.
                    .contentReceiver { transferableContent ->
                        if (!transferableContent.hasMediaType(MediaType.Image)) {
                            return@contentReceiver transferableContent
                        }
                        if (!canAttach || isPreparingFile || isSending) {
                            onPasteLocked()
                            // Забираем картинки себе - системный тост не нужен.
                            return@contentReceiver transferableContent.consume { it.uri != null }
                        }
                        transferableContent.consume { item ->
                            if (item.uri != null) {
                                onPastedMedia(item.uri!!)
                                true
                            } else {
                                false
                            }
                        }
                    },
            )
            // Диктовка (VIP): говоришь — текст набирается в поле сам.
            // Пока идёт запись голосового или отправка, кнопка молчит.
            if (isVip && !isSelfChat) {
                IconButton(
                    onClick = {
                        when (dictationState) {
                            VoiceDictation.State.Idle -> {
                                dictationPrefix = inputState.text.toString().trimEnd()
                                VoiceDictation.start(
                                    context = appContext,
                                    onText = { spoken ->
                                        val joined = if (dictationPrefix.isBlank()) spoken else dictationPrefix + " " + spoken
                                        inputState.edit { replace(0, length, joined) }
                                    },
                                    onError = { error ->
                                        val message = when (error) {
                                            VoiceDictation.Error.MODEL_UNAVAILABLE -> R.string.dictation_model_needed
                                            VoiceDictation.Error.MIC_UNAVAILABLE -> R.string.dictation_mic_error
                                            VoiceDictation.Error.RECOGNIZE_FAILED -> R.string.dictation_error
                                        }
                                        android.widget.Toast.makeText(
                                            appContext,
                                            appContext.getString(message),
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                    },
                                )
                            }
                            else -> VoiceDictation.stop()
                        }
                    },
                    enabled = !isSending && !isPreparingFile && !voice.recording && !voice.processing,
                    modifier = Modifier.size(40.dp),
                ) {
                    when (dictationState) {
                        VoiceDictation.State.Preparing -> ApuPremiumSpinner(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        VoiceDictation.State.Listening -> Icon(
                            Icons.Filled.Stop,
                            contentDescription = stringResource(R.string.dictation_stop),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        VoiceDictation.State.Idle -> Icon(
                            Icons.Filled.KeyboardVoice,
                            contentDescription = stringResource(R.string.dictation_start),
                            tint = Color(0xFF5A6472),
                        )
                    }
                }
            }
            val hasDraft = inputState.text.isNotBlank()
            IconButton(
                onClick = { if (canAttach) onVideoNoteClick() else onVideoNoteLocked() },
                enabled = !isSending && !isSelfChat && !isPreparingFile && !voice.recording &&
                    !voice.processing && voice.previewUri == null,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Filled.Videocam,
                    contentDescription = stringResource(R.string.video_note_record),
                    tint = if (canAttach) Color(0xFF5A6472) else Color(0xFF9AA3AF),
                )
            }
            IconButton(
                onClick = {
                    if (hasDraft) onSend()
                    else if (canAttach) voice.toggle() else onVoiceLocked()
                },
                enabled = !isSending && !isSelfChat && !isPreparingFile && dictationState == VoiceDictation.State.Idle,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (hasDraft) MaterialTheme.colorScheme.primary else Color.White),
            ) {
                Icon(
                    imageVector = if (hasDraft) Icons.Filled.Send else Icons.Filled.Mic,
                    contentDescription = stringResource(if (hasDraft) R.string.action_send else R.string.voice_record),
                    tint = if (hasDraft) Color.White else Color(0xFF5A6472),
                )
            }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // «Сообщения от него не открываются». Это премиальный стиль из
            // «Логов»: золотая плашка с нитью и блеском под текстом, чёрные
            // чернила (контраст проверен контрактом »4.5), кнопка справа.
            if (keyDesync && !isSelfChat) {
                val noticeShape = RoundedCornerShape(16.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .apuPremiumLift(8.dp, noticeShape, ApuGold.copy(alpha = 0.45f))
                        .clip(noticeShape)
                        .background(apuGoldBrush(), noticeShape)
                        .border(1.dp, Color.White.copy(alpha = 0.45f), noticeShape)
                        .apuPremiumThread(shape = noticeShape, inset = 18.dp)
                        .apuPremiumGloss(noticeShape, intensity = 0.8f, topFraction = 0.55f)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_peer_key_stale),
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuGoldInk,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(ApuGoldDeep)
                            .clickable(onClick = onKeyDesyncAction)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            stringResource(R.string.chat_resend_key),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            // р241: переписка с собственным узлом. Такое случается, если в
            // контакты попал свой же адрес (в профиле есть «Мой QR» - его
            // легко отсканировать самому). Объясняем честно: собеседника
            // здесь нет, а устройства одной личности синхронизируются сами.
            if (isSelfChat) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFFFF3CD))
                        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_own_node),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF1E2430),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            // Раунд 152: активность читаем НАПРЯМУЮ из inputState - раньше
            // она шла через родителя (snapshotFlow -> onTextChange ->
            // recomposition), и кнопка активировалась с задержкой; плюс
            // золотая заливка и белый текст (как в темах) - видно сразу.
            if (voice.recording || voice.processing) {
                com.vladimir.messenger.ui.components.VoiceRecordBar(voice)
            }
            if (scheduled.isNotEmpty()) {
                com.vladimir.messenger.ui.components.ScheduledSendBanner(
                    items = scheduled,
                    onCancel = onCancelScheduled,
                )
            }
            if (showVoiceEffectPicker) {
                com.vladimir.messenger.ui.components.VoiceEffectPickerDialog(
                    selected = voice.effect,
                    onSelected = voice.selectEffect,
                    onDismiss = { showVoiceEffectPicker = false },
                )
            }
            if (showSendOptions) {
                com.vladimir.messenger.ui.components.SendOptionsDialog(
                    onDismiss = { showSendOptions = false },
                    onPick = { choice ->
                        showSendOptions = false
                        onSendChoice(choice)
                    },
                )
            }
        }
    }
}
