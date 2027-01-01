package com.vladimir.messenger.ui.components.pet

import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vladimir.messenger.data.pet.cat.CatBehavior
import com.vladimir.messenger.data.pet.cat.blendPose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val BLEND_MS = 250L

/** Какой клип играет и с какого момента. Кадр меняется только в фазе отрисовки. */
@Stable
class CatPlayer {
    var clipId by mutableStateOf("idle")
        private set
    var mirrored by mutableStateOf(false)

    internal var startedAt by mutableLongStateOf(SystemClock.uptimeMillis())
    internal var blendFrom: Map<String, Float>? = null
    internal var lastPose: Map<String, Float> = emptyMap()
    internal val frame = mutableLongStateOf(0L)

    fun play(id: String) {
        blendFrom = lastPose
        startedAt = SystemClock.uptimeMillis()
        clipId = id
        frame.longValue = startedAt
    }
}

/** Загрузка спрайтов вне главного потока; null, пока не готово. */
@Composable
fun rememberCatAssets(): CatAssets? {
    val context = LocalContext.current
    val assets by produceState<CatAssets?>(null, context) {
        value = withContext(Dispatchers.IO) { runCatching { CatAssets.load(context) }.getOrNull() }
    }
    return assets
}

/** true, если в системе анимации выключены — тогда кот стоит неподвижно. */
@Composable
fun systemAnimationsOff(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/** Сам кот. Квадратный холст не перехватывает касания. */
@Composable
fun CatSprite(
    assets: CatAssets,
    player: CatPlayer,
    animate: Boolean,
    modifier: Modifier = Modifier,
    onKnock: () -> Unit = {},
) {
    val owner = LocalLifecycleOwner.current
    val renderer = remember(assets) { CatRenderer(assets) }

    LaunchedEffect(animate, owner, player.clipId, player.startedAt) {
        if (!animate) return@LaunchedEffect
        // Кадры идут только пока экран виден.
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val clip = assets.clips[player.clipId] ?: return@repeatOnLifecycle
            var knockIndex = 0
            while (true) {
                val now = SystemClock.uptimeMillis()
                val t = (now - player.startedAt) / 1000f
                while (knockIndex < clip.knocks.size && t >= clip.knocks[knockIndex]) {
                    if (t - clip.knocks[knockIndex] < 0.2f) onKnock()
                    knockIndex++
                }
                player.frame.longValue = now
                if (!clip.loop && t > clip.durationSec + 0.1f) break
                delay(CatBehavior.frameDelayMs(player.clipId))
            }
        }
    }

    Canvas(modifier) {
        val now = player.frame.longValue
        val clip = assets.clips[player.clipId] ?: return@Canvas
        val t = if (animate) ((now - player.startedAt).coerceAtLeast(0L)) / 1000f else 0f
        var pose = clip.sample(assets.fps, t)
        val from = player.blendFrom
        if (animate && from != null) {
            pose = blendPose(from, pose, (now - player.startedAt) / BLEND_MS.toFloat())
        }
        player.lastPose = pose
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            val scale = size.width / CAT_WORLD
            native.scale(scale, scale)
            renderer.draw(native, clip.view, pose, player.mirrored)
            native.restore()
        }
    }
}
