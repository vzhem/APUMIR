package com.vladimir.messenger.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Large native Android emoji with a restrained glossy animated halo. */
@Composable
fun ShinyEmoji(
    emoji: String,
    fontSize: androidx.compose.ui.unit.TextUnit = 26.sp,
    modifier: Modifier = Modifier,
) {
    // Статичный глянец: эмодзи может быть много в одном окне, бесконечная
    // пульсация каждого держала бы кадр даже в полном простое.
    val phase = com.vladimir.messenger.ui.motion.decorativePhaseState(0f, 4200)
    fun wave() = kotlin.math.sin(phase.value * 2f * kotlin.math.PI.toFloat())
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size((fontSize.value * 1.18f).dp)
                .graphicsLayer {
                    val pulse = 1f + 0.05f * wave()
                    scaleX = pulse
                    scaleY = pulse
                }
                .background(
                    Brush.radialGradient(
                        listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
                    ),
                    CircleShape,
                ),
        )
        Text(
            emoji,
            fontSize = fontSize,
            textAlign = TextAlign.Center,
            modifier = Modifier.graphicsLayer {
                translationX = wave() * 1.2f
            },
        )
    }
}
