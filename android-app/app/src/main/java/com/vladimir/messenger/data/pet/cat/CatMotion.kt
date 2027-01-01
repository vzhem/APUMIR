package com.vladimir.messenger.data.pet.cat

import kotlin.random.Random

/**
 * Чистая логика анимации кота (без Android) — проверяется JVM-тестами.
 * Повторяет веб-эталон src/cat/engine.ts один в один.
 */
enum class CatView { FRONT, SIDE, SLEEP }

class CatClip(
    val view: CatView,
    val durationSec: Float,
    val loop: Boolean,
    val knocks: List<Float>,
    private val tracks: Map<String, FloatArray>,
) {
    fun sample(fps: Int, timeSec: Float): Map<String, Float> {
        val t = if (loop) timeSec % durationSec else timeSec.coerceIn(0f, durationSec)
        val f = t * fps
        val pose = HashMap<String, Float>(tracks.size * 2)
        for ((key, v) in tracks) {
            val i = f.toInt().coerceIn(0, v.size - 1)
            val j = (i + 1).coerceAtMost(v.size - 1)
            pose[key] = if (key == "eyes") v[i] else v[i] + (v[j] - v[i]) * (f - i)
        }
        return pose
    }
}

private val DISCRETE = setOf(
    "eyes", "hideArmR", "zzz", "ripple", "hearts", "pawX", "pawY", "pawS", "pawRot", "ballX", "ballRot",
)

/** Мягкий переход из предыдущей позы в новую, k = 0..1. */
fun blendPose(from: Map<String, Float>, to: Map<String, Float>, k: Float): Map<String, Float> {
    if (k >= 1f) return to
    val out = HashMap<String, Float>()
    for (key in from.keys + to.keys) {
        val def = if (key == "sx" || key == "sy" || key == "s") 1f else 0f
        val b = to[key] ?: def
        val a = from[key] ?: def
        out[key] = if (key in DISCRETE) b else a + (b - a) * k
    }
    return out
}

/** Что кот делает сам. Веса подобраны так, чтобы он чаще гулял и отдыхал. */
object CatBehavior {
    const val IDLE_BEFORE_VISIT_MS = 25_000L

    val DANCES = listOf("toctoc", "michico", "tecktonik", "nohands", "jingle", "shoulders", "crab")

    private val WEIGHTS = listOf(
        "walk" to 20, "sleep" to 14, "peek" to 14, "knock" to 10, "groom" to 10,
        "stretch" to 7, "yarn" to 9, "jump" to 5, "spin" to 3, "dance" to 8,
    )

    fun pickRoutine(random: Random = Random.Default, previous: String? = null): String {
        // после танца сразу ещё один танец не выпадает
        val pool = WEIGHTS.filter { it.first != previous && !(it.first == "dance" && previous in DANCES) }
        var roll = random.nextInt(pool.sumOf { it.second })
        for ((id, weight) in pool) {
            roll -= weight
            if (roll < 0) return if (id == "dance") DANCES[random.nextInt(DANCES.size)] else id
        }
        return "walk"
    }

    /** Частота кадров: спокойные позы рисуем реже, чтобы беречь батарею. */
    fun frameDelayMs(clipId: String): Long = when (clipId) {
        "sleep" -> 100L
        "idle" -> 50L
        else -> 33L
    }
}
