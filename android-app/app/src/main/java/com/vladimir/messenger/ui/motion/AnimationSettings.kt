package com.vladimir.messenger.ui.motion

import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.MotionDurationScale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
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

object AnimationSettings {
    private const val PREFS = "apu_animation_preferences"
    private val mutable = MutableStateFlow(AnimationPreferences())
    private val effectiveMutable = MutableStateFlow(AnimationPreferences())
    val state = mutable.asStateFlow()
    private val batteryMutable = MutableStateFlow<Int?>(null)
    val battery = batteryMutable.asStateFlow()
    val effectiveState = effectiveMutable.asStateFlow()
    private val savingMutable = MutableStateFlow(false)
    /** For features with their own switch (pet cameo) that must still respect saving. */
    val saving = savingMutable.asStateFlow()
    private var powerSave = false
    private var thermalHot = false
    private var thermalListener: Any? = null
    private var initialized = false
    private var receiverRegistered = false
    private var batteryPercent: Int? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                synchronized(this@AnimationSettings) {
                    powerSave = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
                    publish()
                }
                return
            }
            if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            synchronized(this@AnimationSettings) {
                batteryPercent = if (level >= 0 && scale > 0) (level.toLong() * 100 / scale).toInt().coerceIn(0, 100) else null
                batteryMutable.value = batteryPercent
                publish()
            }
        }
    }

    @Synchronized fun init(context: Context) {
        if (initialized) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        mutable.value = AnimationPreferences(
            decorations = prefs.getBoolean("decorations", false), avatars = prefs.getBoolean("avatars", false),
            gifChat = prefs.getBoolean("gif_chat", false), gifPicker = prefs.getBoolean("gif_picker", false),
            stickerChat = prefs.getBoolean("sticker_chat", false), stickerPicker = prefs.getBoolean("sticker_picker", false),
            storyAdvance = prefs.getBoolean("story_advance", false), transitions = prefs.getBoolean("transitions", false),
            reactions = prefs.getBoolean("reactions", false), sendAppearance = prefs.getBoolean("send_appearance", false),
            deleteParticles = prefs.getBoolean("delete_particles", false),
            wallpaperEffect = prefs.getBoolean("wallpaper_effect", false), storyMotion = prefs.getBoolean("story_motion", false),
            stopStoryVideo = prefs.getBoolean("stop_story_video", false),
            autoSaving = prefs.getBoolean("auto_saving", false), batteryThreshold = prefs.getInt("battery_threshold", 30).coerceIn(1, 100),
        )
        initialized = true
        updateReceiver(context)
    }

    @Synchronized fun set(context: Context, value: AnimationPreferences) {
        init(context)
        val v = value.copy(batteryThreshold = value.batteryThreshold.coerceIn(1, 100))
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("decorations", v.decorations).putBoolean("avatars", v.avatars)
            .putBoolean("gif_chat", v.gifChat).putBoolean("gif_picker", v.gifPicker)
            .putBoolean("sticker_chat", v.stickerChat).putBoolean("sticker_picker", v.stickerPicker)
            .putBoolean("story_advance", v.storyAdvance).putBoolean("transitions", v.transitions)
            .putBoolean("reactions", v.reactions).putBoolean("send_appearance", v.sendAppearance)
            .putBoolean("delete_particles", v.deleteParticles)
            .putBoolean("wallpaper_effect", v.wallpaperEffect).putBoolean("story_motion", v.storyMotion)
            .putBoolean("stop_story_video", v.stopStoryVideo)
            .putBoolean("auto_saving", v.autoSaving).putInt("battery_threshold", v.batteryThreshold).apply()
        mutable.value = v
        updateReceiver(context)
    }

    private fun updateReceiver(context: Context) {
        val app = context.applicationContext
        if (mutable.value.autoSaving && !receiverRegistered) {
            // ACTION_BATTERY_CHANGED is a system-only, sticky broadcast: no polling.
            val initial = app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            app.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            receiverRegistered = true
            val power = app.getSystemService(PowerManager::class.java)
            powerSave = power?.isPowerSaveMode == true
            if (Build.VERSION.SDK_INT >= 29 && power != null) {
                thermalHot = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
                val listener = PowerManager.OnThermalStatusChangedListener { status ->
                    synchronized(this@AnimationSettings) {
                        thermalHot = status >= PowerManager.THERMAL_STATUS_SEVERE
                        publish()
                    }
                }
                power.addThermalStatusListener(listener)
                thermalListener = listener
            }
            if (initial != null) receiver.onReceive(app, initial)
        } else if (!mutable.value.autoSaving && receiverRegistered) {
            app.unregisterReceiver(receiver)
            receiverRegistered = false
            batteryPercent = null
            batteryMutable.value = null
            powerSave = false
            thermalHot = false
            if (Build.VERSION.SDK_INT >= 29) {
                (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let {
                    app.getSystemService(PowerManager::class.java)?.removeThermalStatusListener(it)
                }
                thermalListener = null
            }
        }
        publish()
    }

    private fun publish() {
        effectiveMutable.value = mutable.value.effective(batteryPercent, powerSave, thermalHot)
        savingMutable.value = mutable.value.savingActive(batteryPercent, powerSave, thermalHot)
    }
}

@Composable
fun animationPreferences(): AnimationPreferences {
    val context = LocalContext.current
    remember(context) { AnimationSettings.init(context) }
    val state by AnimationSettings.effectiveState.collectAsStateWithLifecycle()
    return state
}

@Composable
fun chosenAnimationPreferences(): AnimationPreferences {
    val context = LocalContext.current
    remember(context) { AnimationSettings.init(context) }
    val state by AnimationSettings.state.collectAsStateWithLifecycle()
    return state
}

/** Never schedules frames in static mode or while the screen is not resumed. */
@Composable
fun decorativePhase(rest: Float, durationMs: Int = 4200): Float =
    decorativePhaseState(rest, durationMs).value

/**
 * Consumers can read the phase in drawing rather than invalidate composition.
 *
 * Decorations tick at [DecorClock.FRAME_MS] (30 fps) instead of the display rate. All
 * consumers wake on the same time grid, so their invalidations share one frame and the
 * phase is identical everywhere.
 */
@Composable
internal fun decorativePhaseState(rest: Float, durationMs: Int): State<Float> {
    val enabled = animationPreferences().decorations
    val owner = LocalLifecycleOwner.current
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ -> resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val phase = remember { mutableFloatStateOf(rest) }
    LaunchedEffect(enabled, resumed, durationMs, rest) {
        // Honour the system "remove animations" switch, as InfiniteTransition did.
        if (!enabled || !resumed || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            phase.floatValue = rest
            return@LaunchedEffect
        }
        while (true) {
            phase.floatValue = DecorClock.phase(SystemClock.uptimeMillis(), durationMs)
            delay(DecorClock.delayToNextTick(SystemClock.uptimeMillis()))
        }
    }
    return phase
}
