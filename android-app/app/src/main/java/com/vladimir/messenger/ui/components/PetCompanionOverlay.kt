package com.vladimir.messenger.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.pet.PetProgressStore
import kotlinx.coroutines.delay
import kotlin.random.Random

private enum class PetPose { HIDDEN, PEEKING, WALKING, SLEEPING, LEAVING }

/** An occasional, local-only pet cameo; its timer runs only while the feature is enabled. */
@Composable
fun PetCompanionOverlay(
    visible: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val revision by PetProgressStore.revision.collectAsState()
    val progress = remember(context, revision) { PetProgressStore.read(context) }
    val drawable = when (progress.selectedPet) {
        PetProgressStore.PET_SUNBEAM -> R.drawable.pet_option_sunbeam
        PetProgressStore.PET_SKY_DRAGON -> R.drawable.pet_option_sky_dragon
        else -> R.drawable.pet_option_ginger_cat
    }
    val enabled = visible && progress.enabled && progress.animationEnabled
    var pose by remember { mutableStateOf(PetPose.HIDDEN) }
    var lastTouchAt by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    var appearsFromRight by remember { mutableStateOf(false) }
    var sleepPosition by remember { mutableStateOf(0.35f) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            // Observe taps in the initial pass without consuming them, so the screen below
            // remains fully interactive while still resetting the idle timer.
            .pointerInput(enabled) {
                if (enabled) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.any { it.pressed && !it.previousPressed }) {
                                lastTouchAt = SystemClock.elapsedRealtime()
                            }
                        }
                    }
                }
            },
    ) {
        content()

        val sideX = if (appearsFromRight) maxWidth + 100.dp else -100.dp
        val peekX = if (appearsFromRight) maxWidth - 44.dp else -44.dp
        val sleepX = (maxWidth - 92.dp).coerceAtLeast(0.dp) * sleepPosition
        val walkX = if (appearsFromRight) -106.dp else maxWidth + 106.dp
        val targetX = when (pose) {
            PetPose.HIDDEN, PetPose.LEAVING -> sideX
            PetPose.PEEKING -> peekX
            PetPose.WALKING -> walkX
            PetPose.SLEEPING -> sleepX
        }
        val x by animateDpAsState(
            targetValue = targetX,
            animationSpec = tween(durationMillis = if (pose == PetPose.WALKING) 5_200 else 520),
            label = "pet_cameo_x",
        )
        val y by animateDpAsState(
            targetValue = (maxHeight - 112.dp).coerceAtLeast(0.dp),
            animationSpec = tween(durationMillis = 520),
            label = "pet_cameo_y",
        )

        if (enabled && pose != PetPose.HIDDEN) {
            PetCameoSticker(
                drawable = drawable,
                pose = pose,
                x = x,
                y = y,
                mirrored = appearsFromRight,
                onTap = { pose = PetPose.LEAVING },
            )
        }

        LaunchedEffect(enabled, progress.selectedPet, owner) {
            if (!enabled) {
                pose = PetPose.HIDDEN
                return@LaunchedEffect
            }
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    // Start a fresh idle window after returning from background.
                    lastTouchAt = SystemClock.elapsedRealtime()
                    while (true) {
                        // Long idle gaps plus a random interval keep the cameo occasional, not distracting.
                        delay(Random.nextLong(35_000L, 80_001L))
                        val idleFor = SystemClock.elapsedRealtime() - lastTouchAt
                        if (pose != PetPose.HIDDEN || idleFor < 35_000L) continue

                        appearsFromRight = Random.nextBoolean()
                        if (Random.nextInt(5) == 0) {
                            sleepPosition = Random.nextFloat() * 0.72f + 0.08f
                            pose = PetPose.SLEEPING
                            delay(20_000L)
                            if (pose == PetPose.SLEEPING) pose = PetPose.LEAVING
                        } else {
                            pose = PetPose.PEEKING
                            delay(Random.nextLong(4_000L, 7_001L))
                            if (pose == PetPose.PEEKING) {
                                pose = if (Random.nextInt(3) == 0) PetPose.WALKING else PetPose.LEAVING
                            }
                        }
                    }
                } finally {
                    pose = PetPose.HIDDEN
                }
            }
        }

        LaunchedEffect(pose) {
            when (pose) {
                PetPose.WALKING -> {
                    delay(5_300L)
                    if (pose == PetPose.WALKING) pose = PetPose.HIDDEN
                }
                PetPose.LEAVING -> {
                    delay(1_100L)
                    if (pose == PetPose.LEAVING) pose = PetPose.HIDDEN
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun PetCameoSticker(
    drawable: Int,
    pose: PetPose,
    x: Dp,
    y: Dp,
    mirrored: Boolean,
    onTap: () -> Unit,
) {
    val waving = pose == PetPose.PEEKING
    val sleeping = pose == PetPose.SLEEPING
    val waveTransition = rememberInfiniteTransition(label = "pet_wave")
    val waveAngle by waveTransition.animateFloat(
        initialValue = -22f,
        targetValue = 22f,
        animationSpec = infiniteRepeatable(tween(230), repeatMode = RepeatMode.Reverse),
        label = "pet_wave_angle",
    )
    val contentDescription = stringResource(
        if (sleeping) R.string.pet_animation_wake else R.string.pet_animation_peek,
    )

    Box(
        modifier = Modifier
            .offset(x = x, y = y)
            .size(88.dp)
            .clip(CircleShape)
            .background(Color(0xFFFFF7E5))
            .border(2.dp, Color(0xFFD5A44C), CircleShape)
            .clickable(onClickLabel = contentDescription, onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(drawable),
            contentDescription = contentDescription,
            modifier = Modifier
                .size(122.dp)
                .graphicsLayer {
                    rotationZ = if (sleeping) 90f else 0f
                    scaleX = if (mirrored) -1f else 1f
                },
        )
        if (waving) {
            Text(
                text = "👋",
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .graphicsLayer { rotationZ = waveAngle },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "😉",
                modifier = Modifier.align(Alignment.TopStart),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (sleeping) {
            Text(
                text = "💤",
                modifier = Modifier.align(Alignment.TopEnd),
                style = MaterialTheme.typography.titleLarge,
            )
        }
    }
}
