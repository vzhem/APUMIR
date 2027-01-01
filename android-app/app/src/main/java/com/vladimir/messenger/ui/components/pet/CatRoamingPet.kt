package com.vladimir.messenger.ui.components.pet

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.pet.cat.CatBehavior
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.delay

/**
 * Живой кот поверх экранов: приходит после бездействия, гуляет, стучит, спит, танцует.
 * Касания перехватывает только маленькая зона на самом коте.
 */
@Composable
fun CatRoamingPet(
    enabled: Boolean,
    petName: String,
    lastTouchAt: () -> Long,
) {
    if (!enabled || systemAnimationsOff()) return
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    var visitRequested by remember { mutableStateOf(false) }

    // Пока кота нет на экране — ни кадров, ни декодированных картинок.
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var enteredAt = SystemClock.elapsedRealtime()
            while (true) {
                delay(Random.nextLong(20_000L, 45_001L))
                val idle = SystemClock.elapsedRealtime() - maxOf(lastTouchAt(), enteredAt)
                if (!visitRequested && idle >= CatBehavior.IDLE_BEFORE_VISIT_MS) visitRequested = true
            }
        }
    }
    if (!visitRequested) return
    val assets = rememberCatAssets() ?: return

    val player = remember { CatPlayer() }
    var routine by remember { mutableStateOf<String?>(null) }
    var tap by remember { mutableIntStateOf(0) }
    val position = remember { Animatable(-1f) } // левый край кота в долях ширины экрана

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val normal = 220.dp
        val big = minOf(maxWidth, 380.dp)
        val side = if (player.clipId == "knock") big else normal
        val width = maxWidth
        val fraction = normal / width
        val bottom = (maxHeight - side - 40.dp).coerceAtLeast(0.dp)

        LaunchedEffect(tap) {
            suspend fun show(id: String) {
                player.play(id)
                delay((assets.clips.getValue(id).durationSec * 1000).toLong())
            }
            suspend fun walkTo(target: Float) {
                player.mirrored = target < position.value
                player.play("walk")
                val distanceDp = abs(target - position.value) * width.value
                val millis = (distanceDp / 70f * 1000).toInt().coerceIn(600, 12_000)
                position.animateTo(target, tween(millis, easing = LinearEasing))
                player.mirrored = false
            }
            val fromRight = Random.nextBoolean()
            val outside = if (fromRight) 1.05f else -fraction - 0.05f
            val spot = Random.nextFloat() * (1f - fraction).coerceAtLeast(0f)

            if (tap > 0) {
                // погладили: спящий потягивается и уходит, бодрый радуется и танцует
                if (player.clipId == "sleep") {
                    show("stretch")
                } else {
                    show("happy")
                    show(CatBehavior.DANCES.random())
                }
            } else {
                val next = CatBehavior.pickRoutine(previous = routine)
                routine = next
                if (next == "peek") {
                    position.snapTo((1f - fraction).coerceAtLeast(0f))
                    show("peek")
                    visitRequested = false
                    return@LaunchedEffect
                }
                position.snapTo(outside)
                walkTo(if (next == "knock") ((1f - fraction) / 2f) else spot)
                when (next) {
                    "walk" -> Unit
                    "sleep" -> {
                        player.play("sleep")
                        delay(20_000L)
                        show("stretch")
                    }
                    "knock" -> {
                        position.snapTo((1f - big / width) / 2f)
                        show("knock")
                        position.snapTo((1f - fraction) / 2f)
                        show("wave")
                    }
                    else -> show(next)
                }
            }
            walkTo(if (position.value > (1f - fraction) / 2f) 1.05f else -fraction - 0.05f)
            visitRequested = false
        }

        Box(
            Modifier
                .offset { IntOffset((position.value * width.toPx()).roundToInt(), bottom.roundToPx()) }
                .requiredSize(side),
        ) {
            CatSprite(
                assets = assets,
                player = player,
                animate = true,
                modifier = Modifier.fillMaxSize(),
                onKnock = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
            )
            val label = stringResource(
                if (player.clipId == "sleep") R.string.pet_animation_wake else R.string.pet_cat_stroke,
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
                    .size(width = 104.dp, height = if (player.clipId == "sleep") 90.dp else 160.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = label,
                    ) { if (player.clipId != "happy") tap++ },
            )
            if (petName.isNotEmpty() && (player.clipId == "wave" || player.clipId == "happy" || player.clipId == "peek")) {
                Text(
                    text = petName,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF674619),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFFFF4D9))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}
