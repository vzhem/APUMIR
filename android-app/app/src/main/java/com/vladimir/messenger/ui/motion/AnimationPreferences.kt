package com.vladimir.messenger.ui.motion

// =============================================================================
// ANIMATIONPREFERENCES.KT — чистые правила выбора эффектов (без Android-типов).
// =============================================================================
// Вынесено из AnimationSettings.kt (задача 87): data class не тянет ни одного
// Android/Compose импорта, поэтому правила «экономия только по согласию»
// проверяются JVM-тестами в чистом Kotlin-харнесе CI, а не только Gradle.
// =============================================================================

/** Chosen effects are local to this device. Automatic saving never overwrites them. */
data class AnimationPreferences(
    val decorations: Boolean = false,
    val avatars: Boolean = false,
    val gifChat: Boolean = false,
    val gifPicker: Boolean = false,
    val stickerChat: Boolean = false,
    val stickerPicker: Boolean = false,
    val storyAdvance: Boolean = false,
    val transitions: Boolean = false,
    val reactions: Boolean = false,
    val sendAppearance: Boolean = false,
    val deleteParticles: Boolean = false,
    val wallpaperEffect: Boolean = false,
    val storyMotion: Boolean = false,
    // Content playback is separate from decorative effects and their presets.
    val stopStoryVideo: Boolean = false,
    val autoSaving: Boolean = false,
    val batteryThreshold: Int = 30,
) {
    val allEnabled get() = decorations && avatars && gifChat && gifPicker && stickerChat && stickerPicker &&
        storyAdvance && transitions && reactions && sendAppearance && deleteParticles && wallpaperEffect && storyMotion

    fun withAllEffects(enabled: Boolean) = copy(
        decorations = enabled, avatars = enabled, gifChat = enabled, gifPicker = enabled,
        stickerChat = enabled, stickerPicker = enabled, storyAdvance = enabled, transitions = enabled,
        reactions = enabled, sendAppearance = enabled, deleteParticles = enabled, wallpaperEffect = enabled, storyMotion = enabled,
    )
    /** Automatic saving stays opt-in: without [autoSaving] no system signal changes anything. */
    fun savingActive(batteryPercent: Int?, powerSave: Boolean = false, thermalHot: Boolean = false): Boolean =
        autoSaving && (powerSave || thermalHot ||
            (batteryPercent != null && batteryPercent >= 0 && batteryPercent < batteryThreshold))

    fun effective(batteryPercent: Int?, powerSave: Boolean = false, thermalHot: Boolean = false): AnimationPreferences =
        if (savingActive(batteryPercent, powerSave, thermalHot)) withAllEffects(false) else this

    companion object { fun all(enabled: Boolean) = AnimationPreferences().withAllEffects(enabled) }
}
