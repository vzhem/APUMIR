package com.vladimir.messenger.data.pet

import android.content.Context
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.rank.RankWire
import com.vladimir.messenger.data.referral.ReferralRankStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local-only companion progress. No message text or remote data is stored. */
object PetProgressStore {
    const val POINTS_PER_LEVEL = 100
    const val MAX_LEVEL = 3
    const val MAX_POINTS = (MAX_LEVEL - 1) * POINTS_PER_LEVEL
    const val DAILY_FRIENDS_REQUIRED = 3
    const val DAILY_TASK_POINTS = 1

    const val PET_GINGER_CAT = "ginger_cat"
    const val PET_SUNBEAM = "sunbeam"
    const val PET_SKY_DRAGON = "sky_dragon"
    val availablePets = listOf(PET_GINGER_CAT, PET_SUNBEAM, PET_SKY_DRAGON)

    fun unlockLevelFor(petId: String): Int = when (petId) {
        PET_GINGER_CAT -> 1
        PET_SUNBEAM -> 2
        PET_SKY_DRAGON -> 3
        else -> Int.MAX_VALUE
    }

    private const val PREFS = "apu_pet_progress_v1"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_ANIMATION_ENABLED = "animation_enabled"
    private const val KEY_PET = "selected_pet"
    private const val KEY_POINTS = "points"
    private const val KEY_DAY = "daily_day"
    private const val KEY_FRIENDS = "daily_friends"
    private const val KEY_DAILY_DONE = "daily_done"

    private val _revision = kotlinx.coroutines.flow.MutableStateFlow(0)
    val revision: kotlinx.coroutines.flow.StateFlow<Int> = _revision

    data class Progress(
        val enabled: Boolean,
        val animationEnabled: Boolean,
        val selectedPet: String,
        val points: Int,
        val level: Int,
        val pointsIntoLevel: Int,
        val dailyFriendsCount: Int,
        val dailyTaskDone: Boolean,
    )

    @Synchronized
    fun read(context: Context, nowMs: Long = System.currentTimeMillis()): Progress {
        val prefs = preferences(context)
        val points = prefs.getInt(KEY_POINTS, 0).coerceIn(0, MAX_POINTS)
        val day = todayKey(nowMs)
        val savedDay = prefs.getString(KEY_DAY, null)
        val friends = if (savedDay == day) prefs.getStringSet(KEY_FRIENDS, emptySet()).orEmpty().size else 0
        val taskDone = savedDay == day && prefs.getBoolean(KEY_DAILY_DONE, false)
        return Progress(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            animationEnabled = prefs.getBoolean(KEY_ANIMATION_ENABLED, true),
            selectedPet = prefs.getString(KEY_PET, PET_GINGER_CAT)
                ?.takeIf { it in availablePets && unlockLevelFor(it) <= PetProgressPolicy.levelFor(points) }
                ?: PET_GINGER_CAT,
            points = points,
            level = PetProgressPolicy.levelFor(points),
            pointsIntoLevel = PetProgressPolicy.pointsIntoLevel(points),
            dailyFriendsCount = friends.coerceAtMost(DAILY_FRIENDS_REQUIRED),
            dailyTaskDone = taskDone,
        )
    }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        val prefs = preferences(context)
        if (prefs.getBoolean(KEY_ENABLED, false) == enabled) return
        prefs.edit().putBoolean(KEY_ENABLED, enabled).commit()
        changed()
    }

    @Synchronized
    fun setAnimationEnabled(context: Context, enabled: Boolean) {
        val prefs = preferences(context)
        if (prefs.getBoolean(KEY_ANIMATION_ENABLED, true) == enabled) return
        if (!prefs.edit().putBoolean(KEY_ANIMATION_ENABLED, enabled).commit()) return
        _revision.value += 1
    }

    @Synchronized
    fun selectPet(context: Context, petId: String) {
        require(petId in availablePets)
        require(unlockLevelFor(petId) <= read(context).level) { "Pet is not unlocked yet" }
        val prefs = preferences(context)
        if (prefs.getString(KEY_PET, PET_GINGER_CAT) == petId) return
        prefs.edit().putString(KEY_PET, petId).commit()
        _revision.value += 1
    }

    /**
     * Call after a successful outgoing text send in a one-to-one chat. Only
     * distinct peer IDs are retained for the local day; message content is never
     * passed here or inspected. One point is awarded once the three-friend task
     * is complete, and the task cannot be repeated again that day.
     */
    @Synchronized
    fun recordSuccessfulFriendMessage(context: Context, friendId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (friendId.isBlank()) return false
        val friendNode = RankWire.canonicalNodeId(friendId)
        val ownNode = RankWire.canonicalNodeId(RustBridge.nodeId())
        if (friendNode != null && friendNode == ownNode) return false
        val localFriendId = friendNode ?: friendId.trim().lowercase(Locale.ROOT)
        val prefs = preferences(context)
        if (!prefs.getBoolean(KEY_ENABLED, false)) return false

        val day = todayKey(nowMs)
        val previousDay = prefs.getString(KEY_DAY, null)
        val friends = if (previousDay == day) {
            prefs.getStringSet(KEY_FRIENDS, emptySet()).orEmpty().toMutableSet()
        } else {
            mutableSetOf()
        }
        if (prefs.getBoolean(KEY_DAILY_DONE, false) && previousDay == day) return false
        if (!friends.add(localFriendId)) return false

        val editor = prefs.edit()
            .putString(KEY_DAY, day)
            .putStringSet(KEY_FRIENDS, friends)
        var awarded = false
        if (friends.size >= DAILY_FRIENDS_REQUIRED) {
            val points = prefs.getInt(KEY_POINTS, 0).coerceIn(0, MAX_POINTS)
            if (points < MAX_POINTS) {
                editor.putInt(KEY_POINTS, points + DAILY_TASK_POINTS)
                awarded = true
            }
            editor.putBoolean(KEY_DAILY_DONE, true)
        } else {
            editor.putBoolean(KEY_DAILY_DONE, false)
        }
        if (!editor.commit()) return false

        if (awarded) changed()
        else _revision.value += 1
        return awarded
    }

    /** Each completed pet level contributes one rank unit beyond level one. */
    fun rankBonus(context: Context): Int {
        val progress = read(context)
        return PetProgressPolicy.rankBonus(progress.points)
    }

    private fun changed() {
        _revision.value += 1
        ReferralRankStore.notifyChanged()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun todayKey(nowMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(nowMs))
}
