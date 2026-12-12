package com.vladimir.messenger.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.roundToPx

/**
 * Lets media extend through a bubble's horizontal content padding while keeping
 * the surrounding text inset. The bubble surface remains responsible for
 * clipping the media to its own rounded outline.
 */
fun Modifier.edgeToEdgeInBubble(horizontalInset: Dp): Modifier = layout { measurable, constraints ->
    val insetPx = horizontalInset.roundToPx().coerceAtLeast(0)
    val extraPx = insetPx * 2
    val maxWidth = if (constraints.hasBoundedWidth) {
        (constraints.maxWidth + extraPx).coerceAtMost(Int.MAX_VALUE - 1)
    } else {
        constraints.maxWidth
    }
    val minWidth = (constraints.minWidth + extraPx).coerceAtMost(maxWidth)
    val placeable = measurable.measure(
        constraints.copy(minWidth = minWidth, maxWidth = maxWidth),
    )
    val width = (placeable.width - extraPx)
        .coerceAtLeast(constraints.minWidth)
        .coerceAtMost(constraints.maxWidth)
    layout(width, placeable.height) {
        placeable.place(-insetPx, 0)
    }
}
