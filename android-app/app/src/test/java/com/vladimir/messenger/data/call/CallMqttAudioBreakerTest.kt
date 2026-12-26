package com.vladimir.messenger.data.call

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallMqttAudioBreakerTest {
    @Test
    fun initiallyAllows() {
        assertTrue(CallMqttAudioBreaker().allows(0L))
    }

    @Test
    fun opensAfterTwoConsecutiveFailures() {
        val breaker = CallMqttAudioBreaker(openMs = 5_000L)
        breaker.onResult(false, 1_000L)
        assertTrue(breaker.allows(1_000L))
        breaker.onResult(false, 1_200L)
        assertFalse(breaker.allows(1_200L))
        assertFalse(breaker.allows(6_199L))
        assertTrue(breaker.allows(6_200L))
    }

    @Test
    fun successResetsStreak() {
        val breaker = CallMqttAudioBreaker(openMs = 5_000L)
        breaker.onResult(false, 1_000L)
        breaker.onResult(true, 1_100L)
        breaker.onResult(false, 1_200L)
        assertTrue(breaker.allows(1_200L))
    }

    @Test
    fun failureWhileOpenDoesNotExtend() {
        val breaker = CallMqttAudioBreaker(openMs = 5_000L)
        breaker.onResult(false, 0L)
        breaker.onResult(false, 100L)
        breaker.onResult(false, 3_000L)
        assertTrue(breaker.allows(5_100L))
    }
}
