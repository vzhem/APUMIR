package com.vladimir.messenger.ui.motion

import android.content.Context
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Local to this device, not shared with other accounts or devices. */
data class AnimationPreferences(
    val decorations: Boolean = false,
    val avatars: Boolean = false,
    val media: Boolean = true,
    val storyAdvance: Boolean = true,
) {
    val allEnabled get() = decorations && avatars && media && storyAdvance
    companion object {
        fun all(enabled: Boolean) = AnimationPreferences(enabled, enabled, enabled, enabled)
    }
}

object AnimationSettings {
    private const val PREFS = "apu_animation_preferences"
    private val mutable = MutableStateFlow(AnimationPreferences())
    val state = mutable.asStateFlow()
    private var initialized = false

    @Synchronized fun init(context: Context) {
        if (initialized) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        mutable.value = AnimationPreferences(
            decorations = prefs.getBoolean("decorations", false),
            avatars = prefs.getBoolean("avatars", false),
            media = prefs.getBoolean("media", true),
            storyAdvance = prefs.getBoolean("story_advance", true),
        )
        initialized = true
    }

    @Synchronized fun set(context: Context, value: AnimationPreferences) {
        init(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("decorations", value.decorations)
            .putBoolean("avatars", value.avatars)
            .putBoolean("media", value.media)
            .putBoolean("story_advance", value.storyAdvance)
            .apply()
        mutable.value = value
    }
}

@Composable
fun animationPreferences(): AnimationPreferences {
    val context = LocalContext.current
    remember(context) { AnimationSettings.init(context) }
    val state by AnimationSettings.state.collectAsStateWithLifecycle()
    return state
}

/** Never schedules frames in the static mode or while the screen is not resumed. */
@Composable
fun decorativePhase(rest: Float, durationMs: Int = 4200): Float {
    val enabled = animationPreferences().decorations
    val owner = LocalLifecycleOwner.current
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (!enabled || !resumed) return rest
    val transition = rememberInfiniteTransition(label = "apu-decoration")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMs, easing = LinearEasing), RepeatMode.Restart),
        label = "apu-decoration-phase",
    )
    return phase
}
