package com.vladimir.messenger.ui.components

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.vladimir.messenger.ui.motion.animationPreferences

/** Purely visual, triggered after the existing send callback; never awaits transport. */
@Composable
fun ChatSendGlow(trigger: Int) {
    val enabled = animationPreferences().wallpaperEffect
    val glow = remember { Animatable(0f) }
    LaunchedEffect(trigger, enabled) {
        if (!enabled || trigger == 0) { glow.snapTo(0f); return@LaunchedEffect }
        glow.snapTo(0.18f)
        glow.animateTo(0f, tween(450))
    }
    // Recompose only when the glow appears/disappears; alpha is read while drawing.
    val visible by remember { derivedStateOf { glow.value > 0f } }
    if (enabled && visible) {
        Box(Modifier.fillMaxSize().drawBehind {
            val alpha = glow.value
            drawRect(Brush.linearGradient(listOf(
                Color(0xFFFFC75C).copy(alpha = alpha), Color.Transparent,
                Color(0xFF9D78DC).copy(alpha = alpha * 0.6f),
            )))
        })
    }
}
