package com.vladimir.messenger.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.vladimir.messenger.data.diagnostics.NetworkOnlineDays
import com.vladimir.messenger.data.diagnostics.PresenceReportStrings
import com.vladimir.messenger.data.diagnostics.TransferDiagnostics

/**
 * Serializes the cold-start reset, new observations and expiry. Saved online
 * flags are not evidence that a peer survived a process or APK restart.
 *
 * A delayed reset used to erase a new observation; the expiry loop could also
 * write "offline" after a newer heartbeat. Every transition and both database
 * copies now pass through the same mutex. Failed writes are retried, including
 * a partial reset; cancellation is never swallowed.
 */
internal class PresenceRecovery(
    private val resetContacts: suspend () -> Unit,
    private val resetChats: suspend () -> Unit,
    private val onReset: () -> Unit,
    private val updateContact: suspend (String, Boolean, Long) -> Unit,
    private val updateChats: suspend (String, String, Boolean) -> Unit,
    private val onOnline: (String, Long) -> Unit,
    private val onOffline: (String, Boolean) -> Unit,
    private val recordFailure: (String, Exception) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    data class Observation(val lightTouch: Boolean, val becameOnline: Boolean, val seenAtMs: Long)

    private data class Peer(
        var seenAtMs: Long,
        var lastHeavyAtMs: Long,
        var contactId: String?,
        var online: Boolean = true,
        var retiredAtMs: Long = 0L,
        var contactDirty: Boolean = false,
        var chatsDirty: Boolean = false,
    )

    private val mutex = Mutex()
    private val peers = LinkedHashMap<String, Peer>()
    private var initialized = false

    private suspend fun ensureReset() {
        if (initialized) return
        resetContacts()
        resetChats()
        onReset()
        initialized = true
    }

    suspend fun initialize() = mutex.withLock { ensureReset() }

    /** Start one reset and a quiet expiry loop; an observation can initialize first. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        try {
            initialize()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordFailure("initial reset", error)
        }
        while (currentCoroutineContext().isActive) {
            delay(SWEEP_MS)
            try {
                sweep()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordFailure("presence sweep", error)
            }
        }
    }

    /**
     * [eventAtMs] is the original observation time supplied by the core, not
     * the time at which a delayed/retained event happened to be drained.
     * Without a timestamp there is no evidence of freshness.
     */
    suspend fun observe(
        peerId: String,
        contactId: String?,
        eventAtMs: Long?,
        /**
         * Ядро видело соседа в НАШЕЙ локальной сети (`peer_discovered` с
         * `is_local = true`: mDNS или прямое соединение с локального адреса).
         *
         * Зачем здесь: по этому признаку [com.vladimir.messenger.data.file.LanLocalPeers]
         * решает, сканировать ли подсеть в поисках собеседника для прямой
         * передачи файла. Раньше скан шёл всегда — 254 подключения и около
         * четырёх секунд на собеседника, который был в мобильной сети и в LAN
         * не находился никогда. Признак запоминается даже у отброшенного
         * наблюдения: точка, откуда мы видели соседа, верна независимо от
         * того, свежее ли само наблюдение.
         */
        isLocal: Boolean = false,
    ): Observation? =
        mutex.withLock {
            val localNow = nowMs()
            if (isLocal) com.vladimir.messenger.data.file.LanLocalPeers.noteLocal(peerId, localNow)
            else com.vladimir.messenger.data.file.LanLocalPeers.noteRemote(peerId, localNow)
            ensureReset()
            val now = nowMs()
            val eventAt = eventAtMs ?: 0L
            // Почему наблюдение отброшено — отдельным счётчиком на каждую
            // причину: «сосед не в сети» из-за устаревшего события и из-за
            // разбега часов выглядят в базе одинаково, а чинятся по-разному.
            if (now <= 0L || eventAt <= 0L) {
                TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_NO_TIMESTAMP)
                return@withLock null
            }
            if (eventAt > now && eventAt - now > MAX_CLOCK_SKEW_MS) {
                TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_CLOCK_SKEW)
                return@withLock null
            }
            if (now - eventAt > TTL_MS) {
                TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_STALE)
                return@withLock null
            }
            val seenAt = minOf(now, eventAt)
            var peer = peers[peerId]
            // A duplicate retained heartbeat cannot resurrect an explicitly
            // lost peer. A genuinely newer observation may bring it back.
            if (peer != null && !peer.online && seenAt <= peer.seenAtMs) {
                TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_DUPLICATE)
                return@withLock null
            }
            if (peer == null && peers.size >= MAX_TRACKED_PEERS) {
                // Do not evict a contact whose persisted status would otherwise
                // remain online forever. Unknown peers can safely be forgotten.
                val unknown = peers.entries.firstOrNull { it.value.contactId == null }?.key
                if (unknown == null) {
                    TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_LIMIT)
                    return@withLock null
                }
                peers.remove(unknown)
                notifyOffline(unknown, expired = false)
            }
            val wasLive = peer != null && peer.online && now >= peer.seenAtMs &&
                now - peer.seenAtMs <= TTL_MS
            val becameOnline = contactId != null && (!wasLive || peer?.contactId != contactId)
            val heavy = peer == null || !wasLive || becameOnline || now < peer.lastHeavyAtMs ||
                now - peer.lastHeavyAtMs >= DEDUP_MS
            if (peer == null) {
                peer = Peer(seenAt, now, contactId)
                peers[peerId] = peer
            } else {
                peer.seenAtMs = maxOf(peer.seenAtMs, seenAt)
                if (heavy) peer.lastHeavyAtMs = now
                if (peer.contactId != contactId) {
                    peer.contactId = contactId
                    peer.contactDirty = contactId != null
                    peer.chatsDirty = contactId != null
                }
                peer.online = true
            }
            if (contactId != null && (heavy || becameOnline)) peer.contactDirty = true
            if (contactId != null && becameOnline) peer.chatsDirty = true
            publishGauges(now)
            TransferDiagnostics.count(PresenceReportStrings.PRESENCE_OBSERVED)
            TransferDiagnostics.count(
                if (heavy) {
                    PresenceReportStrings.PRESENCE_HEAVY_TOUCH
                } else {
                    PresenceReportStrings.PRESENCE_LIGHT_TOUCH
                },
            )
            if (becameOnline) TransferDiagnostics.count(PresenceReportStrings.PRESENCE_BECAME_ONLINE)
            sync(peerId, peer)
            try {
                onOnline(peerId, peer.seenAtMs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordFailure("online callback", error)
            }
            Observation(lightTouch = !heavy, becameOnline = becameOnline, seenAtMs = peer.seenAtMs)
        }

    suspend fun lost(peerId: String) = mutex.withLock {
        TransferDiagnostics.count(PresenceReportStrings.PRESENCE_LOST)
        ensureReset()
        val peer = peers[peerId]
        if (peer == null) {
            notifyOffline(peerId, expired = false)
        } else {
            retire(peerId, peer, expired = false)
        }
    }

    suspend fun sweep() = mutex.withLock {
        ensureReset()
        val now = nowMs()
        TransferDiagnostics.gauge(PresenceReportStrings.PRESENCE_LAST_SWEEP_AT_MS, now)
        val iterator = peers.iterator()
        while (iterator.hasNext()) {
            val (id, peer) = iterator.next()
            if (peer.online && (now < peer.seenAtMs || now - peer.seenAtMs > TTL_MS)) {
                TransferDiagnostics.count(PresenceReportStrings.PRESENCE_RETIRED_EXPIRED)
                retire(id, peer, expired = true)
            } else {
                // Retry partial writes even if there are no more heartbeats.
                sync(id, peer)
            }
            if (!peer.online && !peer.contactDirty && !peer.chatsDirty &&
                (now < peer.retiredAtMs || now - peer.retiredAtMs > TTL_MS)
            ) iterator.remove()
        }
        publishGauges(now)
    }

    /**
     * Сколько соседей телефон считает в сети ПРЯМО СЕЙЧАС. Считаем живых с
     * непросроченным наблюдением, а не просто флаг: иначе после долгого сна
     * процесса в отчёт попало бы число из прошлой жизни.
     */
    private fun publishGauges(now: Long) {
        var online = 0
        for (peer in peers.values) {
            if (peer.online && now >= peer.seenAtMs && now - peer.seenAtMs <= TTL_MS) online += 1
        }
        TransferDiagnostics.gauge(PresenceReportStrings.PRESENCE_ONLINE_NOW, online.toLong())
        TransferDiagnostics.gauge(PresenceReportStrings.PRESENCE_TRACKED_PEERS, peers.size.toLong())
        // Суточный пик «в сети» — владельцу 2026-12-24 нужна статистика
        // онлайна из логов; копилка пишет на диск только при росте пика.
        NetworkOnlineDays.notePresence(online.toLong(), now)
    }

    private suspend fun retire(peerId: String, peer: Peer, expired: Boolean) {
        if (peer.online) {
            peer.online = false
            peer.retiredAtMs = nowMs()
            peer.contactDirty = peer.contactId != null
            peer.chatsDirty = peer.contactId != null
            notifyOffline(peerId, expired)
        }
        sync(peerId, peer)
    }

    private fun notifyOffline(peerId: String, expired: Boolean) {
        try {
            onOffline(peerId, expired)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordFailure("offline callback", error)
        }
    }

    private suspend fun sync(peerId: String, peer: Peer) {
        val contactId = peer.contactId ?: return
        if (peer.contactDirty) {
            try {
                updateContact(contactId, peer.online, peer.seenAtMs)
                peer.contactDirty = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordFailure("contact presence", error)
            }
        }
        if (peer.chatsDirty) {
            try {
                // Legacy databases can have a contact primary key different
                // from its routing fingerprint; the adapter updates both.
                updateChats(peerId, contactId, peer.online)
                peer.chatsDirty = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordFailure("chat presence", error)
            }
        }
    }

    companion object {
        const val TTL_MS = 200_000L
        const val SWEEP_MS = 60_000L
        /**
         * Как часто один и тот же живой сосед снова считается «тяжёлым».
         *
         * Пульс присутствия в малой сети идёт раз в 60 с (`APU_POWER`:
         * `MQTT_маяк` ~1/мин). Порог 30 с был МЕНЬШЕ периода пульса, поэтому
         * каждый рутинный пульс оказывался «тяжёлым»: он снова дёргал
         * `peer_discovered` → `DeliveryCadence.touch()`, досылку групп,
         * раздачу APK и полный файловый насос. Отчёт `apu-diag/6` (2026-11-24)
         * при простое показал 105 % одного ядра и `file_pump` 554 круга за
         * 1 ч 23 мин — это и есть цена «тяжести» на каждом пульсе.
         *
         * 90 с — больше периода пульса: рутинное «я тут» остаётся лёгким
         * (обновляется только `lastSeen`), а настоящие события — новый сосед,
         * возврат после пропажи, смена привязки — по-прежнему тяжёлые сразу.
         */
        const val DEDUP_MS = 90_000L
        const val MAX_CLOCK_SKEW_MS = 60_000L
        const val MAX_TRACKED_PEERS = 4_096
    }
}
