package com.vladimir.messenger.data.push

/**
 * How often this process may try to put OUR epoch on the wire for one peer.
 *
 * Why it is not just a timer. An offer is a durable relay frame: it lives a week
 * and is what a peer returning from a multi-day offline period uses as our
 * address. Sending it on every presence pulse would fill that queue; sending it
 * never would leave a stale peer without an address. The right unit is not time
 * but *progress*: while the generation has not been delivered anywhere, retry
 * with a bounded backoff, and stop as soon as one path accepted it.
 *
 * Delivery here means "a durable copy exists with the peer's relay or the
 * mailbox accepted the write" - not that the peer read it. Neither path can
 * prove the second, and the relay copy exists exactly for the interval when the
 * peer cannot be reached at all.
 */
internal object EpochOfferAttempts {
    /** How many failed attempts before the backoff stops growing. */
    private const val MAX_GROWTH = 6

    /** First retry after a failed attempt: a presence pulse may arrive sooner. */
    const val BASE_BACKOFF_MS: Long = 5 * 60_000L

    /** Upper bound: a peer that stays away for days is retried hourly, not never. */
    const val MAX_BACKOFF_MS: Long = 60 * 60_000L

    /**
     * After a DELIVERED offer, an ordinary send does not repeat it sooner.
     *
     * The epoch has not rotated and a durable copy already exists, so a second
     * frame adds a queue row without adding a chance of being found.
     *
     * Шесть часов, как и у пассивного пути. Раньше здесь стояло 15 минут:
     * активный фанaут групп повторно предлагал уже доставленное поколение
     * каждые 15 минут КАЖДОМУ пиру, включая тех, кто удалил приложение или
     * давно не появлялся (отчёт 2026-12-22: `эпоха_своя:
     * обычным_сообщением=7694`, `чужая пересылка=4762` в очередях). Новое
     * поколение и переустановка идут сразу — их чистит
     * [PushEpochPublish.notePeerEpochApplied].
     */
    const val DELIVERED_INTERVAL_MS: Long = 6 * 60 * 60_000L

    /**
     * Backoff for the next attempt after [failures] consecutive failures.
     *
     * One failure -> base, two -> twice, and so on up to an hour: five, ten,
     * twenty, forty, then an hour.
     */
    fun backoffMs(failures: Int): Long {
        if (failures <= 0) return 0L
        val growth = failures.coerceAtMost(MAX_GROWTH)
        return (BASE_BACKOFF_MS shl (growth - 1)).coerceAtMost(MAX_BACKOFF_MS)
    }

    /**
     * Should an offer be attempted now?
     *
     * @param lastAttemptAtMs  0 when no attempt was made in this process; a new
     *                         generation clears it, so the first offer is immediate.
     * @param failures         consecutive failures since the last delivered offer;
     *                         0 means the last attempt was delivered (or none was made).
     * @param nowMs            wall clock; may have moved backwards.
     */
    fun due(lastAttemptAtMs: Long, failures: Int, nowMs: Long): Boolean {
        if (lastAttemptAtMs <= 0L) return true
        // A clock that moved backwards must not freeze offers for hours.
        if (nowMs < lastAttemptAtMs) return true
        val wait = if (failures <= 0) DELIVERED_INTERVAL_MS else backoffMs(failures)
        return nowMs - lastAttemptAtMs >= wait
    }
}
