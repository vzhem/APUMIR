package com.vladimir.messenger.ui.components

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            VoiceDictation.State.Idle -> DictationHeadIcon(
                tint = Color(0xFF5A6472),
                contentDescription = stringResource(R.string.dictation_start),
            )
        }
    }
}

/**
 * Значок диктовки: лицо человека в профиль (вид сбоку) и буква «А» у рта —
 * голос становится текстом. Анфас-вриант владелец не понял (задача 54),
 * поэтому голова повёрнута в профиль вправо, буква — ровно у губ.
 * Микрофон здесь не рисуем: он значит запись голосового, а не набор текста.
 */
@Composable
private fun DictationHeadIcon(tint: Color, contentDescription: String) {
    val measurer = rememberTextMeasurer()
    val letter = remember(tint) {
        measurer.measure(
            AnnotatedString("А"),
            TextStyle(color = tint, fontSize = 12.sp, fontWeight = FontWeight.Bold),
        )
    }
    Canvas(
        modifier = Modifier
            .size(26.dp)
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
    ) {
        val w = size.width
        val h = size.height
        fun p(x: Float, y: Float) = Offset(w * x, h * y)
        // Контур профиля: макушка → лоб → нос → губы → подбородок → челюсть →
        // шея → плечо → спина обратно к макушке. Координаты — доли холста.
        val profile = Path().apply {
            val start = p(0.30f, 0.05f)
            moveTo(start.x, start.y)
            var c1 = p(0.45f, 0.05f); var c2 = p(0.505f, 0.15f); var end = p(0.51f, 0.27f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // лоб к брови
            c1 = p(0.52f, 0.33f); c2 = p(0.57f, 0.395f); end = p(0.555f, 0.45f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // нос, кончик
            c1 = p(0.53f, 0.475f); c2 = p(0.505f, 0.495f); end = p(0.505f, 0.52f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // под носом
            c1 = p(0.525f, 0.54f); c2 = p(0.52f, 0.56f); end = p(0.51f, 0.575f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // губы; рот ≈ 0.56h
            c1 = p(0.525f, 0.615f); c2 = p(0.51f, 0.66f); end = p(0.50f, 0.685f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // подбородок
            c1 = p(0.45f, 0.73f); c2 = p(0.39f, 0.745f); end = p(0.355f, 0.735f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // челюсть к уху
            val neck = p(0.355f, 0.85f)
            lineTo(neck.x, neck.y) // шея спереди
            c1 = p(0.315f, 0.89f); c2 = p(0.22f, 0.915f); end = p(0.13f, 0.93f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // плечо
            val bottom = p(0.06f, 0.95f)
            lineTo(bottom.x, bottom.y)
            c1 = p(0.105f, 0.82f); c2 = p(0.12f, 0.63f); end = p(0.13f, 0.45f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // затылок снизу
            c1 = p(0.14f, 0.25f); c2 = p(0.19f, 0.09f); end = p(0.30f, 0.05f)
            cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y) // затылок к макушке
            close()
        }
        drawPath(
            profile, tint,
            style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // Глаз.
        drawCircle(tint, radius = 0.9.dp.toPx(), center = p(0.415f, 0.305f))
        // Буква «А» у рта: голос выходит изо рта и становится текстом.
        drawText(
            letter,
            topLeft = Offset(w * 0.615f, h * 0.56f - letter.size.height / 2),
        )
    }
}
