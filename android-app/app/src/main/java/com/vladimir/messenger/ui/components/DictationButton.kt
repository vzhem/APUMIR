package com.vladimir.messenger.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.rank.FeatureRankPolicy
import com.vladimir.messenger.data.rank.RankCapability
import com.vladimir.messenger.data.referral.ReferralRankStore
import com.vladimir.messenger.data.voice.VoiceDictation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Кнопка диктовки текста голосом: говоришь в микрофон — текст набирается в
 * поле сам, как в Telegram. Всё считается на телефоне тем же Vosk, что
 * расшифровывает голосовые (`VoiceDictation`), звук наружу не уходит.
 *
 * Владелец 2026-12-24: «добавить функцию для ВИП пользователей чтобы они
 * могли как в телеграм говорить в микрофон и текст набирался бы сам в
 * сообщение», затем уточнение: «Сделай чтобы эта функция работала с третьего
 * ранга диктовка текста голосом. Также сделай эту функцию для групп и каналов».
 *
 * Кнопка видна с третьего ранга («Круг друзей») — `RankCapability.DICTATION`;
 * до него её просто нет. Одна и та же кнопка живёт в панели ввода личного
 * чата и внутри полей групп и каналов (`ApuBubbleField(dictation = true)`).
 */
@Composable
fun DictationButton(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    var canDictate by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        canDictate = withContext(Dispatchers.IO) {
            runCatching {
                FeatureRankPolicy.isAllowed(
                    ReferralRankStore.qualifiedDirectCount(appContext),
                    RankCapability.DICTATION,
                )
            }.getOrDefault(false)
        }
    }
    if (!canDictate) return

    val dictationState by VoiceDictation.state.collectAsStateWithLifecycle()
    // Уже набранный текст на момент старта: сказанное дописывается к нему.
    var prefix by remember { mutableStateOf("") }
    // Уход с экрана посреди диктовки останавливает микрофон честно.
    DisposableEffect(Unit) {
        onDispose { VoiceDictation.stop() }
    }

    IconButton(
        onClick = {
            when (dictationState) {
                VoiceDictation.State.Idle -> {
                    prefix = value.trimEnd()
                    VoiceDictation.start(
                        context = appContext,
                        onText = { spoken ->
                            val joined = if (prefix.isBlank()) spoken else prefix + " " + spoken
                            onValueChange(joined)
                        },
                        onError = { error ->
                            val message = when (error) {
                                VoiceDictation.Error.MODEL_UNAVAILABLE -> R.string.dictation_model_needed
                                VoiceDictation.Error.MIC_UNAVAILABLE -> R.string.dictation_mic_error
                                VoiceDictation.Error.RECOGNIZE_FAILED -> R.string.dictation_error
                            }
                            Toast.makeText(appContext, appContext.getString(message), Toast.LENGTH_LONG).show()
                        },
                    )
                }
                else -> VoiceDictation.stop()
            }
        },
        enabled = enabled,
        modifier = modifier.size(40.dp),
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
