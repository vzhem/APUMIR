package com.vladimir.messenger.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay

/** Only additions after the previous tail, not history loads, sorting or search results. */
internal fun appendedMessageIds(previous: List<String>?, current: List<String>): Set<String> {
    if (previous == null || current.isEmpty()) return emptySet()
    if (previous.isEmpty()) return current.toSet()
    val oldTail = previous.last()
    val index = current.indexOf(oldTail)
    if (index < 0) return emptySet() // a different snapshot or too large a jump
    val known = previous.toHashSet()
    return current.drop(index + 1).filterNot { it in known }.toSet()
}

/** Bounded snapshots; this visual bookkeeping never participates in send/delivery. */
@Composable
fun rememberRecentMessageIds(conversation: Any?, ids: List<String>, enabled: Boolean, ready: Boolean = true): Set<String> {
    var previous by remember(conversation) { mutableStateOf<List<String>?>(null) }
    var recent by remember(conversation) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(conversation, ids, enabled, ready) {
        if (!ready) { recent = emptySet(); return@LaunchedEffect }
        val next = ids.takeLast(20)
        recent = if (enabled) appendedMessageIds(previous, next) else emptySet()
        previous = next
        if (recent.isNotEmpty()) {
            delay(600)
            recent = emptySet()
        }
    }
    return recent
}

fun Modifier.messageAppearance(animate: Boolean): Modifier = composed {
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(animate) {
        if (animate) {
            alpha.snapTo(0f)
            alpha.animateTo(1f, tween(260))
        } else alpha.snapTo(1f)
    }
    graphicsLayer { this.alpha = alpha.value }
}
