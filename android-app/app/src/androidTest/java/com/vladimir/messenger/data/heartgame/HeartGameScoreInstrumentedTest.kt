package com.vladimir.messenger.data.heartgame

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.data.referral.ReferralRankStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated score preferences: never touches a real identity's game data. */
@RunWith(AndroidJUnit4::class)
class HeartGameScoreInstrumentedTest {
    @Test
    fun caughtHeartAndReferralBonusBothSurviveConcurrentWrites() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val id = "ci-score-" + UUID.randomUUID()
        val name = "heart-game-v1-$id"
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(20) {
                assertTrue(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
                val earned = ReferralRankStore.earnedDirectCount(context)
                val initial = HeartGameStore.score(context, id)
                assertTrue("A clean emulator with available score capacity is required", earned < ReferralRankStore.MAX_SUPPORTED_COUNT && initial <= HeartGamePolicy.MAX_SCORE - 1001)
                val ready = CountDownLatch(2)
                val start = CountDownLatch(1)
                val heart = executor.submit<Boolean> {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    HeartGameStore.incrementCaughtScore(context, id)
                }
                val referral = executor.submit<Boolean> {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    HeartGameStore.synchronizeReferralBonuses(context, id, earned + 1)
                }
                assertTrue(ready.await(10, TimeUnit.SECONDS))
                start.countDown()
                assertTrue(heart.get(10, TimeUnit.SECONDS))
                assertTrue(referral.get(10, TimeUnit.SECONDS))
                assertEquals(initial + 1001, HeartGameStore.score(context, id))
                assertEquals(initial + 1001, HeartGameStore.score(context, id))
            }
        } finally {
            executor.shutdownNow()
            context.deleteSharedPreferences(name)
        }
    }
}
