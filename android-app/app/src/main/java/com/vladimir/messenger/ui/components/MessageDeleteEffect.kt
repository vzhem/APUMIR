package com.vladimir.messenger.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vladimir.messenger.ui.motion.animationPreferences
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** A short, local-only visual. It never delays or performs deletion or network work. */
internal class MessageDeleteEffect(private val root: ViewGroup) {
    private data class Bubble(val bounds: Rect, val color: Int)
    private val visible = mutableMapOf<String, Bubble>()
    private var animation: ValueAnimator? = null
    private var overlay: View? = null
    var enabled = false
        set(value) { field = value; if (!value) clear() }

    fun update(id: String, bounds: Rect, color: Color) {
        if (enabled) visible[id] = Bubble(bounds, color.toArgb())
    }
    fun forget(id: String) { visible.remove(id) }

    fun play(id: String) {
        if (!enabled || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) return
        val bubble = visible[id] ?: return
        if (root.width <= 0 || root.height <= 0 || bubble.bounds.width <= 0 || bubble.bounds.height <= 0) return
        stopAnimation()
        val rect = RectF(bubble.bounds.left, bubble.bounds.top, bubble.bounds.right, bubble.bounds.bottom)
        val random = Random(id.hashCode())
        // Fixed particle count: no bitmap capture, message text or per-frame allocations.
        val dots = List(90) {
            Particle(random.nextFloat(), random.nextFloat(), random.nextFloat() - 0.5f, random.nextFloat(), random.nextFloat())
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val density = root.resources.displayMetrics.density
        val effect = object : View(root.context) {
            var progress = 0f
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val t = progress
                paint.color = bubble.color
                paint.alpha = ((1f - min(1f, t * 5f)) * 150).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(rect, 16 * density, 16 * density, paint)
                for (dot in dots) {
                    val fade = (1f - t).coerceIn(0f, 1f)
                    paint.color = if (dot.tone < 0.32f) android.graphics.Color.WHITE else bubble.color
                    paint.alpha = (fade * (140 + 100 * dot.tone)).toInt().coerceIn(0, 255)
                    val x = rect.left + rect.width() * dot.x + dot.drift * 30 * density * t
                    val y = rect.top + rect.height() * dot.y + (12 + dot.speed * 42) * density * t
                    canvas.drawCircle(x, y, max(0.5f, (1f + dot.tone * 1.4f) * density * fade), paint)
                }
            }
        }
        effect.layout(0, 0, root.width, root.height)
        root.overlay.add(effect)
        overlay = effect
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500
            addUpdateListener { effect.progress = it.animatedValue as Float; effect.invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    root.overlay.remove(effect)
                    if (overlay === effect) overlay = null
                }
            })
        }
        animation = animator
        animator.start()
    }
    fun clear() { visible.clear(); stopAnimation() }
    private fun stopAnimation() {
        animation?.cancel()
        animation = null
        overlay?.let { root.overlay.remove(it) }
        overlay = null
    }
    private data class Particle(val x: Float, val y: Float, val drift: Float, val speed: Float, val tone: Float)
}

@Composable
internal fun rememberMessageDeleteEffect(key: Any?): MessageDeleteEffect {
    val root = LocalView.current.rootView as ViewGroup
    val owner = LocalLifecycleOwner.current
    val effect = remember(root, key) { MessageDeleteEffect(root) }
    val enabled = animationPreferences().deleteParticles
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    effect.enabled = enabled && resumed
    DisposableEffect(effect, owner) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (event == Lifecycle.Event.ON_PAUSE) effect.clear()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); effect.clear() }
    }
    return effect
}

@Composable
internal fun MessageDeleteEffect.bubbleModifier(id: String, color: Color): Modifier {
    DisposableEffect(this, id) { onDispose { forget(id) } }
    return if (enabled) Modifier.onGloballyPositioned { update(id, it.boundsInWindow(), color) } else Modifier
}
