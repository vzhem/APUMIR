package com.vladimir.messenger.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Круглая стеклянная кнопка для шапок экранов: та же объёмная поверхность,
 * что у пузырей и полей ввода. Нажатие сжимает кнопку, отпускание возвращает.
 * Размер касания — не меньше 40dp, как того требует удобство нажатия.
 */
@Composable
fun ApuHeaderButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 40.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.92f else 1f,
        animationSpec = tween(durationMillis = if (com.vladimir.messenger.ui.motion.animationPreferences().transitions) 110 else 0),
        label = "headerButtonScale",
    )
    val shape = androidx.compose.foundation.shape.CircleShape
    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .apuPremiumLift(4.dp, shape)
            .apuBubbleSurface(color = Color(0xFFFFF8E8).copy(alpha = if (enabled) 0.97f else 0.75f), shape = shape)
            .border(1.5.dp, ApuGold.copy(alpha = if (enabled) 0.8f else 0.35f), shape)
            .apuPremiumGloss(shape, intensity = 0.35f, topFraction = 0.55f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            // Тёмный знак на светлой золотистой поверхности читается в обеих темах.
            tint = ApuBubbleTextColor.copy(alpha = if (enabled) 0.86f else 0.38f),
            modifier = Modifier.size(size * 0.5f),
        )
    }
}
