package com.vladimir.messenger.data.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Паузы пробуждения после одной попытки.
 *
 * Отчёт владельца на `v11.74.560` (CUBOT KINGKONG 9, 1 ч 16 мин):
 * `пробуждения=2314`, последнее — `no_peer_epoch`, `просьб_об_эпохе=421`,
 * `эпоха_чужая: повтор=926`. Семь собеседников из восьми эпоху присылали, то
 * есть просить было нечего: телефон каждый круг заново шёл в резолвер доверия
 * потому, что чужой исход (`WithinBudget`) снимал паузу «адреса нет».
 */
class WakePausePolicyTest {

    @Test
    fun anAcceptedWakeClearsBothPauses() {
        assertEquals(
            WakePausePolicy.Action.CLEAR,
            WakePausePolicy.decide(PushWakePublish.Outcome.Accepted),
        )
    }

    @Test
    fun aMissingRouteHoldsTheNoEpochPause() {
        // Любая причина «адресовать нечем»: пауза, а не повтор каждые 15 секунд.
        assertEquals(
            WakePausePolicy.Action.HOLD_NO_EPOCH,
            WakePausePolicy.decide(PushWakePublish.Outcome.NoPeerEpoch),
        )
    }

    @Test
    fun missingTrustHoldsTheNoTrustPause() {
        assertEquals(
            WakePausePolicy.Action.HOLD_NO_TRUST,
            WakePausePolicy.decide(PushWakePublish.Outcome.NotRegistered),
        )
    }

    @Test
    fun aSuppressedOrSkippedAttemptLeavesPausesAlone() {
        // Это и был дефект: `WithinBudget` приходил на каждом круге досылки и
        // стирал паузу, поставленную предыдущим `NoPeerEpoch`.
        assertEquals(
            WakePausePolicy.Action.KEEP,
            WakePausePolicy.decide(PushWakePublish.Outcome.WithinBudget),
        )
        assertEquals(
            WakePausePolicy.Action.KEEP,
            WakePausePolicy.decide(PushWakePublish.Outcome.Skipped),
        )
        assertEquals(
            WakePausePolicy.Action.KEEP,
            WakePausePolicy.decide(PushWakePublish.Outcome.Unavailable),
        )
    }

    @Test
    fun onlyTheAbsentRecordJustifiesAskingThePeer() {
        // Запись есть, но не сошлась с привязками — это наша поломка: просьба её
        // не исправит, а превращается в повторяющийся кадр (926 повторов в отчёте).
        assertTrue(WakePausePolicy.shouldRequestEpoch("epoch_missing"))
        assertFalse(WakePausePolicy.shouldRequestEpoch("epoch_unreadable"))
        assertFalse(WakePausePolicy.shouldRequestEpoch("epoch_revoked"))
        assertFalse(WakePausePolicy.shouldRequestEpoch("epoch_malformed"))
        assertFalse(WakePausePolicy.shouldRequestEpoch("signal_not_registered"))
    }

    @Test
    fun thePausesMatchWhatTheReportPromises() {
        assertEquals(10 * 60_000L, WakePausePolicy.noEpochMs)
        assertEquals(60 * 60_000L, WakePausePolicy.noTrustMs)
    }
}
