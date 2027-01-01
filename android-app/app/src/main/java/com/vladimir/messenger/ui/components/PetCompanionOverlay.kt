package com.vladimir.messenger.ui.components

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.unit.IntOffset
import com.vladimir.messenger.ui.motion.AnimationSettings
import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.pet.CatRoamingPet
import com.vladimir.messenger.data.pet.PetProgressStore
import kotlinx.coroutines.delay
import kotlin.random.Random

private enum class PetPose { HIDDEN, PEEKING, WALKING, SLEEPING, DANCING, HAPPY, LEAVING }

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
    remember(context) { AnimationSettings.init(context) }
    val saving by AnimationSettings.saving.collectAsState()
    val enabled = visible && progress.enabled && progress.animationEnabled && !saving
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

        val sideX = if (appearsFromRight) maxWidth + 164.dp else -164.dp
        val peekX = if (appearsFromRight) maxWidth - 116.dp else -116.dp
        val sleepX = (maxWidth - 164.dp).coerceAtLeast(0.dp) * sleepPosition
        val walkX = if (appearsFromRight) -164.dp else maxWidth + 164.dp
        val danceX = if (appearsFromRight) (maxWidth - 164.dp).coerceAtLeast(0.dp) else 16.dp
        val targetX = when (pose) {
            PetPose.HIDDEN, PetPose.LEAVING -> sideX
            PetPose.PEEKING, PetPose.HAPPY -> peekX
            PetPose.WALKING -> walkX
            PetPose.SLEEPING -> sleepX
            PetPose.DANCING -> danceX
        }
        // Kept as State: reading x/y here would recompose the whole overlay (and content()) per frame.
        val x = animateDpAsState(
            targetValue = targetX,
            animationSpec = tween(durationMillis = if (pose == PetPose.WALKING) 5_200 else 520),
            label = "pet_cameo_x",
        )
        val y = animateDpAsState(
            targetValue = (maxHeight - (if (pose == PetPose.HAPPY) 230.dp else 188.dp)).coerceAtLeast(0.dp),
            animationSpec = tween(durationMillis = if (pose == PetPose.HAPPY) 220 else 520),
            label = "pet_cameo_y",
        )

        // Рыжий кот — живой скелет; остальные питомцы работают по-прежнему.
        val isCat = progress.selectedPet == PetProgressStore.PET_GINGER_CAT
        if (isCat) {
            CatRoamingPet(enabled = enabled, petName = progress.petName, lastTouchAt = { lastTouchAt })
        }

        if (!isCat && enabled && pose != PetPose.HIDDEN) {
            PetCameoSticker(
                drawable = drawable,
                pose = pose,
                x = x,
                y = y,
                mirrored = appearsFromRight,
                petName = progress.petName,
                onTap = { pose = if (pose == PetPose.SLEEPING) PetPose.LEAVING else PetPose.HAPPY },
            )
        }

        LaunchedEffect(enabled, progress.selectedPet, owner) {
            if (!enabled || progress.selectedPet == PetProgressStore.PET_GINGER_CAT) {
                pose = PetPose.HIDDEN
                return@LaunchedEffect
            }
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    // Start a fresh idle window after returning from background.
                    lastTouchAt = SystemClock.elapsedRealtime()
                    while (true) {
                        // A moderate randomized interval keeps it visible after a short idle without constant looping.
                        delay(Random.nextLong(20_000L, 45_001L))
                        val idleFor = SystemClock.elapsedRealtime() - lastTouchAt
                        if (pose != PetPose.HIDDEN || idleFor < 25_000L) continue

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
                                pose = when (Random.nextInt(4)) {
                                    0 -> PetPose.DANCING
                                    1 -> PetPose.WALKING
                                    else -> PetPose.LEAVING
                                }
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
                    if (pose == PetPose.WALKING) {
                        appearsFromRight = !appearsFromRight
                        pose = PetPose.HIDDEN
                    }
                }
                PetPose.DANCING -> {
                    delay(3_200L)
                    if (pose == PetPose.DANCING) pose = PetPose.LEAVING
                }
                PetPose.HAPPY -> {
                    delay(1_500L)
                    if (pose == PetPose.HAPPY) pose = PetPose.LEAVING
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
    x: State<Dp>,
    y: State<Dp>,
    mirrored: Boolean,
    petName: String,
    onTap: () -> Unit,
) {
    val waving = pose == PetPose.PEEKING
    val sleeping = pose == PetPose.SLEEPING
    val dancing = pose == PetPose.DANCING
    val happy = pose == PetPose.HAPPY
    val playful = waving || dancing || happy
    val playfulMotion: State<Float> = if (playful) {
        val transition = rememberInfiniteTransition(label = "pet_playful_motion")
        transition.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(if (dancing) 260 else 210), repeatMode = RepeatMode.Reverse),
            label = "pet_playful_phase",
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }
    val contentDescription = stringResource(
        when {
            sleeping -> R.string.pet_animation_wake
            dancing -> R.string.pet_animation_dance
            happy -> R.string.pet_animation_happy
            else -> R.string.pet_animation_peek
        },
    )

    Box(
        modifier = Modifier
            .offset { IntOffset(x.value.roundToPx(), y.value.roundToPx()) }
            .size(width = 164.dp, height = 170.dp)
            .clickable(onClickLabel = contentDescription, onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.align(Alignment.BottomCenter).size(width = 94.dp, height = 18.dp)) {
            drawOval(Color(0x203B2C1A))
        }
        PetCharacterArtwork(
            imageRes = drawable,
            contentDescription = contentDescription,
            size = 158.dp,
            walking = pose == PetPose.WALKING || dancing || happy,
            motion = { playfulMotion.value },
            mirrored = mirrored,
            modifier = Modifier.graphicsLayer {
                rotationZ = if (sleeping) 90f else 0f
                translationY = when {
                    dancing -> playfulMotion.value * 7f
                    happy -> -((playfulMotion.value + 1f) * 7f)
                    else -> 0f
                }
            },
        )
        // Своё имя питомца: облачко появляется, когда питомец машет или
        // радуется, — так имя видно не только в экране питомца.
        if (petName.isNotEmpty() && (waving || happy)) {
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
        if (waving) {
            Text(
                text = "👋",
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .graphicsLayer { rotationZ = playfulMotion.value * 22f },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "😉",
                modifier = Modifier.align(Alignment.TopStart),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (waving) {
            Text(
                text = "😊",
                modifier = Modifier.align(Alignment.BottomEnd),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (dancing) {
            Text(
                text = "💃",
                modifier = Modifier.align(Alignment.TopStart),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "✨",
                modifier = Modifier.align(Alignment.TopEnd),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        if (happy) {
            Text(
                text = "😸",
                modifier = Modifier.align(Alignment.TopEnd),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "💖",
                modifier = Modifier.align(Alignment.BottomStart),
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
