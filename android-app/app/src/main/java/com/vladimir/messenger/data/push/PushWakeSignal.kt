package com.vladimir.messenger.data.push

/**
 * Decides *whether* a correspondent should be woken, and with what.
 *
 * This is the missing direction of the feature: until now the app could receive a
 * signal, register a route and store ciphertext, but nothing ever asked the
 * service to wake the other side, so a sleeping phone was never woken by us.
 *
 * The rules are deliberately narrow, because a wake is the one action in this
 * design that a third party can also trigger - a leaked provider token is enough
 * to post the empty signal. Therefore:
 *
 *  - only a correspondent with a live pin *and* an accepted registration of our
 *    current ACTIVE epoch can be woken: the wake carries a capability derived
 *    from that exact pair, so it cannot address anyone else;
 *  - a wake is only a request to look in the mailbox. It carries no text, no
 *    sender, no chat id and no unread count, and it is never called delivery;
 *  - the budget is bounded and local. A wake already sent for a peer inside
 *    [MIN_INTERVAL_MS] is not sent again: a burst of messages must not become a
 *    burst of provider calls, and a loop of failures must not become a flood.
 *
 * No I/O happens here; the caller owns the transport and the clock.
 */
internal class PushWakeSignal(
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
) {
    /** What the caller learned about a candidate target. */
    class Candidate(
        /** Null while our own route is not registered, so no wake can exist. */
        val material: PushWakeCrypto.Material?,
        /** The journal's last accepted wake for this peer, or 0. */
        val lastWakeAtMs: Long,
    )

    sealed interface Decision {
        /** A wake may be attempted; the caller closes nothing, Material owns that. */
        class Send(val request: PushWakeRequest) : Decision
        /** Too soon after the previous wake for this peer. */
        object TooSoon : Decision
        /** No registered capability for this peer: nothing addressable exists. */
        object NotRegistered : Decision
    }

    fun decide(candidate: Candidate, minIntervalMs: Long = this.minIntervalMs): Decision {
        val material = candidate.material ?: return Decision.NotRegistered
        val now = nowMs()
        val last = candidate.lastWakeAtMs
        if (last > 0 && now >= last && now - last < minIntervalMs) return Decision.TooSoon
        val request = material.wakeRequest() ?: return Decision.NotRegistered
        return Decision.Send(request)
    }

    companion object {
        /**
         * Одна минута на собеседника.
         *
         * Владелец 2026-11-17: «нужно чтобы push работал всегда и в первой
         * очереди». Десять минут были неверны: одно принятое пробуждение
         * глушило следующие девять минут, и новое сообщение ждало, пока
         * собеседник сам проснётся по таймеру. Минута остаётся заслоном от
         * лавины (серия сообщений — не серия вызовов службы), но не отказом
         * разбудить по новому сообщению.
         */
        const val MIN_INTERVAL_MS: Long = 60 * 1000

        /**
         * Пять минут на собеседника — только для ГРУППОВОГО фанaута.
         *
         * Личные чаты держат [MIN_INTERVAL_MS] (решение владельца 2026-11-17:
         * «чтобы push работал всегда и в первой очереди»). Но групповое сообщение
         * будит до 32 непринявших участников на КАЖДОЕ сообщение, и повторный
         * пинёк тому, кого разбудили минуту назад, ничего не добавляет: тот уже
         * проснулся и выгребает почту либо спит и не проснётся от второго
         * сигнала за минуту. Каждый поход при этом оплачивается запросом к
         * Durable Objects (лимит бесплатного аккаунта — 100 000 в сутки).
         */
        const val GROUP_MIN_INTERVAL_MS: Long = 5 * 60 * 1000

        /**
         * `ACCEPTED` means the Worker took the request. It does not mean the peer
         * was woken, saw anything, or that a message exists.
         */
        fun wasAccepted(result: PushHttpClient.WakeResult): Boolean =
            result == PushHttpClient.WakeResult.ACCEPTED
    }
}
