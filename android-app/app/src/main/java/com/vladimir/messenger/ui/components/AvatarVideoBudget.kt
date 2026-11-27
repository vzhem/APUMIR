package com.vladimir.messenger.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** FIFO permits bound the number of expensive video decoders in visible UI. */
internal class AvatarVideoBudget(private val limit: Int = 3) {
    private val mutable = MutableStateFlow<List<Any>>(emptyList())
    val waiting = mutable.asStateFlow()
    @Synchronized fun acquire(token: Any) { if (token !in mutable.value) mutable.value = mutable.value + token }
    @Synchronized fun release(token: Any) { mutable.value = mutable.value.filterNot { it === token } }
    fun allowed(waiting: List<Any>, token: Any): Boolean = waiting.take(limit).any { it === token }
}

private val avatarBudget = AvatarVideoBudget()

@Composable
internal fun rememberAvatarVideoPermit(): Boolean {
    val owner = LocalLifecycleOwner.current
    val token = remember { Any() }
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ -> resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(resumed, token) {
        if (resumed) avatarBudget.acquire(token) else avatarBudget.release(token)
        onDispose { avatarBudget.release(token) }
    }
    val waiting by avatarBudget.waiting.collectAsStateWithLifecycle()
    return resumed && avatarBudget.allowed(waiting, token)
}
