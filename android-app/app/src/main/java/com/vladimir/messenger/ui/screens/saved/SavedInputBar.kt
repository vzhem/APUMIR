package com.vladimir.messenger.ui.screens.saved

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.DictationButton
import com.vladimir.messenger.ui.components.MediaCaptureButton
import com.vladimir.messenger.ui.components.VoiceEffectPickerDialog
import com.vladimir.messenger.ui.components.VoiceRecordBar
import com.vladimir.messenger.ui.components.apuBubbleSurface
import com.vladimir.messenger.ui.components.apuPremiumGloss
import com.vladimir.messenger.ui.components.apuPremiumLift
import com.vladimir.messenger.ui.components.apuPremiumThread
import com.vladimir.messenger.ui.components.rememberVoiceRecorder

/**
 * Нижняя панель ввода «Избранного»: пишем заметку прямо здесь, как сообщение в
 * чате (просьба владельца от 2026-10-06: «в избранное нужно писать как в чате с
 * кнопкой отправить; когда пишешь, чтобы клавиатура не перекрывала»).
 *
 * Сделана по образцу панели чата, а не как новая форма:
 * - тот же светлый пузырь с золотой рамкой ([apuBubbleSurface] на поле);
 * - поле с подсказкой и кнопка «Отправить» ПОД ним во всю ширину — активная
 *   залита золотом, неактивная светлая с серым текстом;
 * - `.imePadding()` на панели: клавиатура её не накрывает (в чате этот приём
 *   проверен на телефоне).
 *
 * Текст сохраняется тем же путём, что и «+» → «Заметка» ([SavedViewModel.addNote]
 * → `SavedItemsRepository.saveText`), поэтому пустое поле ничего не пишет.
 */
@Composable
internal fun SavedInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onVoiceReady: (Uri) -> Unit,
    onAttachFile: () -> Unit,
    onOpenGif: () -> Unit,
    onTakePhoto: (() -> Unit)?,
    onRecordVideo: (() -> Unit)?,
    onFocusChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Тот же приём, что в панели чата: BasicTextField(state) - он же проводит
    // вставку картинок со стикер-клавиатуры в contentReceiver, а не показывает
    // системный тост «приложение не поддерживает вставку изображений».
    val inputState = rememberTextFieldState(text)
    LaunchedEffect(text) {
        if (inputState.text.toString() != text) {
            inputState.edit { replace(0, length, text) }
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { inputState.text.toString() }.collect { onTextChange(it) }
    }
    // Голосовая заметка — как в личном чате (задачи 53–54): та же запись
    // с полосой управления, файл уходит в избранное путём «файл с телефона»
    // (addLocalFile), а не отдельным механизмом.
    val voice = rememberVoiceRecorder(onVoiceReady)
    var showEffectPicker by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 8.dp)
            // Владелец 2026-10-07: «в таком стиле нужно переделать всё приложение».
            // Панель ввода избранного — та же премиальная поверхность, что строки
            // списка и пузыри: подъём, единая подложка, золотая нить, блеск под
            // текстом (сам текст остаётся тёмными чернилами).
            .apuPremiumLift(6.dp)
            .apuBubbleSurface()
            .apuPremiumThread(inset = 16.dp)
            .apuPremiumGloss(intensity = 0.45f, topFraction = 0.55f)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        // Панель инструментов — как в личном чате (задача 55): скрепка
        // (любой файл с телефона), GIF из каталога и эффект голоса.
        // Гео-метка, опрос и расписание здесь не нужны: заметке некому
        // адресовать опрос и незачем откладывать отправку самой себе.
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onAttachFile, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Filled.AttachFile,
                    contentDescription = stringResource(R.string.chat_attach_file),
                    tint = Color(0xFF5A6472),
                )
            }
            ApuTextAction(label = "GIF", onClick = onOpenGif)
            IconButton(
                onClick = { showEffectPicker = true },
                enabled = !voice.recording && !voice.processing,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Filled.GraphicEq,
                    contentDescription = stringResource(R.string.voice_effect_title),
                    tint = Color(0xFF5A6472),
                )
            }
        }
        // Поле с диктовкой и микрофоном в ряд — как панель личного чата
        // (задача 54): диктовка набирает текст сюда же, микрофон пишет
        // голосовую заметку той же полосой, что везде.
        Row(verticalAlignment = Alignment.CenterVertically) {
            MediaCaptureButton(
                onTakePhoto = onTakePhoto,
                onRecordVideo = onRecordVideo,
                enabled = !voice.recording && !voice.processing,
            )
            BasicTextField(
                state = inputState,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color(0xFF1E2430)),
                cursorBrush = SolidColor(Color(0xFF1E2430)),
                decorator = object : TextFieldDecorator {
                    @Composable
                    override fun Decoration(content: @Composable () -> Unit) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .apuBubbleSurface(color = Color.White)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            if (inputState.text.isEmpty()) {
                                Text(
                                    stringResource(R.string.sv_note_hint),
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
                    .onFocusChanged { state -> onFocusChange(state.isFocused) },
            )
            DictationButton(
                value = inputState.text.toString(),
                onValueChange = { inputState.edit { replace(0, length, it) } },
                enabled = !voice.recording && !voice.processing,
            )
            IconButton(
                onClick = { voice.toggle() },
                enabled = !voice.processing,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Filled.Mic,
                    contentDescription = stringResource(R.string.voice_record),
                    tint = if (voice.recording) Color(0xFFE5484D) else Color(0xFF5A6472),
                )
            }
        }
        if (voice.recording || voice.processing) {
            VoiceRecordBar(voice)
        }
        if (showEffectPicker) {
            VoiceEffectPickerDialog(
                selected = voice.effect,
                onSelected = voice.selectEffect,
                onDismiss = { showEffectPicker = false },
            )
        }

        Spacer(Modifier.height(6.dp))

        // Кнопка читает активность прямо из inputState: как в чате, она
        // загорается сразу при первом символе, без задержки на рекомпозицию.
        val canSend = inputState.text.isNotBlank() && !voice.recording && !voice.processing
        ApuTextAction(
            label = stringResource(R.string.action_send),
            onClick = onSend,
            enabled = canSend,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
