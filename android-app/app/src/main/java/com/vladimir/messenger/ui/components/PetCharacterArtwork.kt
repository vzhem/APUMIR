package com.vladimir.messenger.ui.components

import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import com.vladimir.messenger.ui.motion.AnimationSettings
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** Full-body, transparent artwork shared by the pet screen and the roaming cameo. */
@Composable
fun PetCharacterArtwork(
    imageRes: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 148.dp,
    // Lambda: read inside graphicsLayer, so a step does not recompose the picture.
    motion: () -> Float = { 0f },
    walking: Boolean = false,
    mirrored: Boolean = false,
) {
    Image(
        painter = painterResource(imageRes),
        contentDescription = contentDescription,
        modifier = modifier.size(size).graphicsLayer {
            val step = if (walking) motion() else 0f
            rotationZ = step * 3.2f
            translationY = kotlin.math.abs(step) * -4f
            scaleX = if (mirrored) -1f else 1f
        },
    )
}

/** The featured pet takes a short stroll, then returns exactly to its avatar spot. */
@Composable
fun PetShowcase(
    imageRes: Int,
    contentDescription: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    characterSize: Dp = 154.dp,
) {
    val owner = LocalLifecycleOwner.current
    var walking by remember { mutableStateOf(false) }
    var mirrored by remember { mutableStateOf(false) }
    var direction by remember { mutableFloatStateOf(1f) }
    var target by remember { mutableFloatStateOf(0f) }
    val context = LocalContext.current
    remember(context) { AnimationSettings.init(context) }
    val saving by AnimationSettings.saving.collectAsState()
    val step: State<Float> = if (walking) {
        val transition = rememberInfiniteTransition(label = "pet_stroll_steps")
        transition.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(190), repeatMode = RepeatMode.Reverse),
            label = "pet_stroll_phase",
        )
    } else remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(modifier.fillMaxWidth().height(170.dp), contentAlignment = Alignment.Center) {
        val travel = ((maxWidth - characterSize) / 2f).coerceAtLeast(0.dp).coerceAtMost(72.dp)
        val translation = animateDpAsState(
            targetValue = travel * target,
            animationSpec = tween(durationMillis = 1_900),
            label = "pet_stroll_progress",
        )
        Box(
            Modifier.align(Alignment.Center).offset { IntOffset(translation.value.roundToPx(), 0) }.size(width = characterSize, height = 170.dp),
        ) {
            Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(22.dp)) {
                drawOval(
                    color = Color(0x203B2C1A),
                    topLeft = Offset(size.width * .32f, size.height * .42f),
                    size = Size(size.width * .36f, size.height * .42f),
                )
            }
            PetCharacterArtwork(
                imageRes = imageRes,
                contentDescription = contentDescription,
                size = characterSize,
                walking = walking,
                motion = { step.value },
                mirrored = mirrored,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }

    LaunchedEffect(active, saving, owner) {
        if (!active || saving) {
            walking = false
            target = 0f
            return@LaunchedEffect
        }
        try {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(3_500L)
                    val outward = direction
                    direction = -direction
                    mirrored = outward > 0f
                    walking = true
                    target = outward
                    delay(1_950L)
                    mirrored = outward < 0f
                    target = 0f
                    delay(1_950L)
                    walking = false
                }
            }
        } finally {
            walking = false
            target = 0f
        }
    }
}
