package com.vladimir.messenger.data.referral

import android.content.Context
import com.vladimir.messenger.BuildConfig
import com.vladimir.messenger.data.heartgame.HeartGameStore
import com.vladimir.messenger.data.pet.PetProgressStore
import com.vladimir.messenger.data.rank.RankProgressPolicy

/** Local rank-unit calculation and read boundary for referral entitlements. */
object ReferralRankStore {

    /**
     * Счётчик изменений ранга.
     *
     * Значок ранга на главном экране читался ОДИН раз при создании экрана, и
     * промокод его не обновлял: пока список чатов жив, экран не пересоздаётся,
     * и на главной так и висел «Гость», хотя возможности уже открылись.
     * Экраны подписываются на этот поток и перечитывают ранг, когда он реально
     * поменялся - постоянного опроса нет.
     */
    private val _changes = kotlinx.coroutines.flow.MutableStateFlow(0)
    val changes: kotlinx.coroutines.flow.StateFlow<Int> = _changes

    /** Сообщить экранам, что ранг мог измениться. */
    fun notifyChanged() {
        _changes.value = _changes.value + 1
    }
    private const val REAL_PREFS = "apu_referral_qualification"
    private const val REAL_COUNT = "qualified_direct_count_v1"
    private const val TEST_PREFS = "apu_test_entitlements"
    private const val TEST_OVERRIDE = "qualified_direct_override_v1"
    private const val TEST_PREFS_PREFIX = "apu_referral_qualification_test_"
    const val MAX_SUPPORTED_COUNT = 1_000

    /**
     * Единицы, по которым открываются ранги.
     *
     * Игровой счёт теперь является общей шкалой: 1 000 сердечек = +1 единица
     * ранга. Подтверждённые приглашения заранее превращаются в такие же
     * сердечки в [HeartGameStore], поэтому здесь они не прибавляются второй раз.
     * Промокод остаётся отдельным бонусом к рангу и не притворяется игровыми
     * сердечками или приглашённым человеком. Заработанные уровни питомца также
     * добавляются к ранговым единицам, но не к счётчику настоящих приглашений.
     */
    fun qualifiedDirectCount(context: Context): Int =
        (rankUnitsWithoutPet(context) + PetProgressStore.rankBonus(context.applicationContext))
            .coerceAtMost(MAX_SUPPORTED_COUNT)

    /**
     * Existing peer-rank packets carry the established heart/referral/promo
     * total. Keep pet progress local and out of that wire until a separate sync
     * format is agreed.
     */
    fun rankUnitsWithoutPet(context: Context): Int {
        val app = context.applicationContext
        val debugOverride = if (BuildConfig.DEBUG) {
            app.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
                .getInt(TEST_OVERRIDE, -1).takeIf { it >= 0 }
        } else null
        return debugOverride?.coerceAtMost(MAX_SUPPORTED_COUNT) ?: run {
            val earned = earnedDirectCount(context)
            val promo = PromoCodes.bonus(context)
            val heartScore = runCatching {
                HeartGameStore.ownId()?.let { HeartGameStore.score(app, it) }
            }.getOrNull() ?: RankProgressPolicy.referralBonusHearts(earned)
            RankProgressPolicy.rankUnits(heartScore, promo)
        }
    }

    /** Только настоящие приглашения, без промо-бонуса - для честной статистики. */
    fun earnedDirectCount(context: Context): Int =
        ReferralAttributionStore.totalIn(
            context, ReferralAttributionStore.PREFS_NAME, qualifiedDirectCountIn(context, REAL_PREFS),
        )

    /** v1 остаётся зеркалом для диагностики; его отставание не теряет приглашение. */
    @Synchronized
    internal fun creditInvitee(context: Context, invitee: String): Int? =
        creditInviteeIn(context, REAL_PREFS, ReferralAttributionStore.PREFS_NAME, invitee)

    /** Test callers use separate preference files; production always uses the real pair above. */
    @Synchronized
    internal fun creditInviteeIn(context: Context, rankPrefs: String, attributionPrefs: String, invitee: String): Int? {
        requireAllowedStore(rankPrefs)
        val legacy = qualifiedDirectCountIn(context, rankPrefs)
        if (!ReferralAttributionStore.markCreditedIn(context, attributionPrefs, invitee, legacy)) return null
        val total = ReferralAttributionStore.totalIn(context, attributionPrefs, legacy)
        val mirrored = context.applicationContext.getSharedPreferences(rankPrefs, Context.MODE_PRIVATE)
            .edit().putInt(REAL_COUNT, total).commit()
        if (!mirrored) android.util.Log.w("ReferralRankStore", "Legacy referral count mirror was not saved")
        notifyChanged()
        return total
    }

    @Synchronized
    internal fun creditQualifiedDirectIn(context: Context, prefsName: String, by: Int): Int {
        requireAllowedStore(prefsName)
        if (by <= 0) return qualifiedDirectCountIn(context, prefsName)
        val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val current = prefs.getInt(REAL_COUNT, 0).coerceIn(0, MAX_SUPPORTED_COUNT)
        val next = current + by.coerceAtMost(MAX_SUPPORTED_COUNT - current)
        if (next == current) return current
        prefs.edit().putInt(REAL_COUNT, next).commit()
        notifyChanged()
        return next
    }

    /** Значение настоящего счётчика без учёта debug-override. */
    @Synchronized
    internal fun qualifiedDirectCountIn(context: Context, prefsName: String): Int {
        requireAllowedStore(prefsName)
        return context.applicationContext
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .getInt(REAL_COUNT, 0)
            .coerceIn(0, MAX_SUPPORTED_COUNT)
    }

    /** Test APK only. Release builds reject synthetic entitlement writes. */
    internal fun setDebugOverride(context: Context, qualifiedDirectCount: Int): Boolean {
        check(BuildConfig.DEBUG) { "Test rank override is unavailable in release builds" }
        require(qualifiedDirectCount in 0..MAX_SUPPORTED_COUNT)
        return context.applicationContext
            .getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(TEST_OVERRIDE, qualifiedDirectCount)
            .commit()
    }

    internal fun clearDebugOverride(context: Context): Boolean {
        check(BuildConfig.DEBUG)
        return context.applicationContext
            .getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(TEST_OVERRIDE)
            .commit()
    }

    private fun requireAllowedStore(prefsName: String) {
        require(prefsName == REAL_PREFS || prefsName.startsWith(TEST_PREFS_PREFIX)) {
            "Unexpected referral rank store"
        }
    }
}
