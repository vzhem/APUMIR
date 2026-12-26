package com.vladimir.messenger.data.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The offer is a durable address, so it is retried by progress, not by a timer.
 *
 * A phone that returns after a day finds the address only if the offer was put
 * on the wire while it was away; a phone that keeps failing must not turn every
 * presence pulse into another relay frame.
 */
class EpochOfferAttemptsTest {
    private val now = 1_700_000_000_000L

    @Test fun aFirstAttemptIsAlwaysAllowed() {
        assertTrue(EpochOfferAttempts.due(0L, 0, now))
        assertTrue(EpochOfferAttempts.due(0L, 9, now))
    }

    @Test fun failuresGrowTheWindowUpToAnHour() {
        assertEquals(0L, EpochOfferAttempts.backoffMs(0))
        assertEquals(EpochOfferAttempts.BASE_BACKOFF_MS, EpochOfferAttempts.backoffMs(1))
        assertEquals(EpochOfferAttempts.BASE_BACKOFF_MS * 2, EpochOfferAttempts.backoffMs(2))
        assertEquals(EpochOfferAttempts.BASE_BACKOFF_MS * 4, EpochOfferAttempts.backoffMs(3))
        assertEquals(EpochOfferAttempts.MAX_BACKOFF_MS, EpochOfferAttempts.backoffMs(5))
        assertEquals(EpochOfferAttempts.MAX_BACKOFF_MS, EpochOfferAttempts.backoffMs(60))
    }

    @Test fun aDeliveryStopsFurtherAttemptsUntilTheNextGeneration() {
        // Nothing more to send: the durable copy is already out.
        assertFalse(EpochOfferAttempts.due(now - 1_000, 0, now))
        // Nor straight after the interval, only at its end.
        assertTrue(
            EpochOfferAttempts.due(now - EpochOfferAttempts.DELIVERED_INTERVAL_MS, 0, now),
        )
        // A new generation clears the attempt mark, so it goes out at once.
        assertTrue(EpochOfferAttempts.due(0L, 0, now))
    }

    @Test fun aFailedAttemptIsRetriedAfterItsBackoffOnly() {
        assertFalse(
            EpochOfferAttempts.due(now - EpochOfferAttempts.BASE_BACKOFF_MS + 1_000, 1, now),
        )
        assertTrue(EpochOfferAttempts.due(now - EpochOfferAttempts.BASE_BACKOFF_MS, 1, now))
        // Two failures wait longer than one.
        assertFalse(EpochOfferAttempts.due(now - EpochOfferAttempts.BASE_BACKOFF_MS, 2, now))
        assertTrue(EpochOfferAttempts.due(now - EpochOfferAttempts.BASE_BACKOFF_MS * 2, 2, now))
    }

    @Test fun aClockRollbackDoesNotFreezeTheAddress() {
        assertTrue(EpochOfferAttempts.due(now + 6 * 3_600_000, 4, now))
    }

    @Test fun aDeliveredOfferIsRepeatedRarelySoDeadPeersGoQuiet() {
        // Владелец 2026-12-22: «не тратятся лишние запросы кто офлайн или кто
        // только что вышел из офлайна». Повтор УЖЕ доставленного поколения —
        // редкость (как у пассивного пути — шесть часов), а не каждые 15 минут:
        // удалённые приложения и давние пиры не должны получать кадры вечно.
        assertTrue(EpochOfferAttempts.DELIVERED_INTERVAL_MS >= 6 * 60 * 60_000L)
    }
}
