package com.vladimir.messenger.data.story

/** Private local metadata, never exported by diagnostics. Body remains in StoryStore. */
internal data class StoryDeliveryEntry(val storyId: String, val owner: String, val peer: String,
    val createdAtMs: Long, val revoke: Boolean = false, val nextPart: Int = 0, val nextAttemptAtMs: Long = 0,
    /** Сколько раз эта часть уже отказала. Только локальные метаданные, не уходят в отчёт. */
    val failedAttempts: Long = 0L)

internal class StoryDeliveryQueue(entries: List<StoryDeliveryEntry> = emptyList()) {
    private val rows = entries.filter { valid(it) }.distinctBy { Triple(it.owner, it.storyId, it.peer) }.take(MAX_ENTRIES).toMutableList()
    fun snapshot(): List<StoryDeliveryEntry> = rows.toList()
    fun enqueue(storyId: String, owner: String, peers: List<String>, createdAt: Long, revoke: Boolean): Boolean {
        val desired = peers.filter { it.length in 1..256 }.distinct().map { StoryDeliveryEntry(storyId, owner, it, createdAt, revoke) }
        if (desired.any { !valid(it) }) return false
        val kept = rows.filterNot { it.owner == owner && it.storyId == storyId && (revoke || !it.revoke) }
        if (kept.size + desired.size > MAX_ENTRIES) {
            if (revoke) { rows.clear(); rows.addAll(kept); rows.addAll(desired.take(MAX_ENTRIES - kept.size)) }
            return false
        }
        // Do not resurrect an older publish after a revoke for the same story/peer.
        if (!revoke && rows.any { it.owner == owner && it.storyId == storyId && it.revoke }) return false
        rows.clear(); rows.addAll(kept); rows.addAll(desired); return true
    }
    fun purge(now: Long): Int {
        val old = rows.size
        rows.removeAll { now - it.createdAtMs >= TTL_MS || it.createdAtMs > now + 300_000 }
        return old - rows.size
    }

    /**
     * Собеседник только что появился в сети: снять отсрочку его записей, чтобы
     * пакет ушёл именно в это окно. Без этого пакет ждал своей минуты и мог
     * пропустить короткое появление получателя — а при живом соседе внешний
     * канал закрыт правилом «рой прежде внешнего», и другого пути уже нет.
     *
     * Появление — новый шанс: сбрасываем и минутную отсрочку, и накопленный
     * отказ, иначе после потолка запись осталась бы недоставляемой до конца
     * суток. Записи без отказа не трогаем: будить их незачем.
     */
    fun wake(peer: String, owner: String, now: Long): Int {
        var woken = 0
        for (index in rows.indices) {
            val row = rows[index]
            if (row.peer != peer || row.owner != owner || row.nextAttemptAtMs <= now) continue
            rows[index] = row.copy(nextAttemptAtMs = 0, failedAttempts = 0L)
            woken++
        }
        return woken
    }

    /**
     * Появление собеседника возвращает в очередь записи, уже дошедшие до
     * потолка: до конца суток они иначе стояли бы без шанса.
     *
     * Запись, у которой ещё не кончился минутный шаг, получает только сброс
     * счётчика — сдвигать её очередь незачем, она и так следующая.
     */
    fun resetForPresence(peer: String, owner: String, now: Long): Int {
        var reset = 0
        for (index in rows.indices) {
            val row = rows[index]
            if (row.peer != peer || row.owner != owner || row.failedAttempts == 0L) continue
            val due = row.nextAttemptAtMs <= now
            rows[index] = row.copy(nextAttemptAtMs = if (due) 0 else row.nextAttemptAtMs, failedAttempts = 0L)
            reset++
        }
        return reset
    }

    fun due(now: Long, owner: String? = null): List<StoryDeliveryEntry> =
        rows.filter { it.nextAttemptAtMs <= now && it.failedAttempts < MAX_ATTEMPTS &&
            (owner == null || it.owner == owner) }.take(16)
    fun contains(entry: StoryDeliveryEntry): Boolean = entry in rows
    fun result(entry: StoryDeliveryEntry, accepted: Boolean, packetCount: Int, now: Long) {
        val index = rows.indexOf(entry)
        if (index < 0) return // A revoke replaced this generation while send was in flight.
        rows.removeAt(index)
        if (accepted) {
            if (entry.nextPart + 1 >= packetCount) return
            rows.add(entry.copy(nextPart = entry.nextPart + 1, nextAttemptAtMs = now, failedAttempts = 0L))
            return
        }
        val attempts = entry.failedAttempts + 1L
        if (attempts > MAX_ATTEMPTS) return
        // На потолке запись остаётся в очереди, но прямой повтор для неё
        // закрыт: due() её не отдаёт, пока собеседник не появится в сети.
        rows.add(entry.copy(
            nextAttemptAtMs = now + 60_000,
            failedAttempts = attempts,
        ))
    }
    fun remove(entry: StoryDeliveryEntry) { rows.remove(entry) }
    companion object {
        const val MAX_ENTRIES = 256
        const val TTL_MS = 24L * 60 * 60 * 1000

        /**
         * Потолок неудачных прямых попыток для ОДНОЙ части одному получателю.
         *
         * Шаг повтора — минута, очередь живёт 24 часа: без потолка одна часть
         * успевала уйти в отказ ≈1440 раз за сутки, и отчёты `story_packet_attempts`
         * показывали тысячи при 1–2 принятых (server7 3890, server10 3888). Это
         * прямая нога: пакет при отказе остаётся в очереди ядра и уходит брокером
         * или роем, поэтому бесконечный прямой повтор только держал насос службы.
         * 32 попытки — это полчаса минутных повторов, дальше история просто
         * догоняется ядром, как и раньше.
         */
        const val MAX_ATTEMPTS = 32L
        fun valid(entry: StoryDeliveryEntry) = entry.storyId.length in 1..100 && entry.owner.length in 1..256 &&
            entry.peer.length in 1..256 && entry.createdAtMs > 0 && entry.nextPart in 0..119 &&
            entry.nextAttemptAtMs >= 0 && entry.failedAttempts in 0L..MAX_ATTEMPTS
    }
}
