package com.vladimir.messenger.data.push

import android.content.Context
import android.util.Log
import java.util.concurrent.CancellationException
import java.util.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The single call site through which ordinary sending announces this device's
 * own epoch to a correspondent.
 *
 * Push is a *second* path, not a replacement: the message has already been
 * written and handed to the existing transport when this runs, so every outcome
 * here is best effort. Nothing in this file changes a message status, retries a
 * send, or reports delivery — it only makes the reply path possible.
 *
 * While the gate is closed (every shipped build) it returns immediately, without
 * touching a journal, a database or the network.
 */
internal object PushEpochPublish {

    /*
     * Почему объявление ограничено ПРОГРЕССОМ, а не интервалом.
     *
     * Владелец 2026-11-18: «у нас точно не копятся ненужные строчки отправок?»
     * Каждое объявление — отдельная строка в очереди, и повтор на каждое
     * сообщение разговора её забивал. Прежний ответ — 15 минут для активного
     * пути и 6 часов для фонового — ошибался в другую сторону: пауза
     * отсчитывалась от ЛЮБОЙ попытки, включая неудачную, а отметка «эпоха
     * объявлена» хранилась у нашей собственной записи. Собеседник после суток
     * офлайна так и не получал адрес, хотя телефон считал его объявленным
     * (отчёт 2026-12-03: `no_peer_epoch` при свежей регистрации).
     *
     * Теперь единица измерения — прогресс: пока ни один путь не дал durable
     * копии, повтор идёт со ступенчатой паузой ([EpochOfferAttempts]) и не
     * зависит от возраста отметки об объявлении.
     */

    /** id-подсказка ядру: анонс эпохи — пробуждение и адрес (высший класс). */
    private const val PUSH_WAKE_ID_PREFIX = "push1-"

    /**
     * Одна ПРОСЬБА об эпохе на пару за пять минут.
     *
     * Окно обычного объявления здесь не годится: просьба нужна
     * раньше, чем истечёт четверть часа, иначе разговор начнётся с пустого
     * пробуждения. Но и «снимать ограничитель совсем» нельзя — в отчёте
     * `v11.74.560` это дало 421 просьбу за час на семь собеседников.
     */
    private const val EPOCH_REQUEST_INTERVAL_MS = 5 * 60_000L

    /**
     * Сколько раз паре уже ПРОСИЛИ эпоху и ответа не было.
     *
     * Отчёт владельца CUBOT KINGKONG 9 (2026-11-23, 3 ч 23 мин, переписки ноль):
     * `просьб_об_эпохе=649`, `эпоха_чужая: повтор=1281`, последнее пробуждение —
     * `no_peer_epoch`. Пятнадцать-шестнадцать пар на старых сборках не отвечают
     * никогда, а просьба уходила каждой паре каждые пять минут всю сессию.
     * Счётчик делает окно ступенчатым (см. [EpochRequestGate.requestWindowMs]):
     * настоящий ответ снимает его в [notePeerEpochArrived].
     */
    private val unansweredRequests = java.util.concurrent.ConcurrentHashMap<String, Int>()

    // Ограничители переживают перезапуск процесса. OEM-киллеры на слабых телефонах
    // сносят процесс десятки раз в день; чисто RAM-карты каждый старт начинали
    // окна просьб и объявлений заново (отчёт server7, v11.74.635: просьб_об_эпохе
    // 2900 при живых ограничителях внутри одного процесса). Пишем три карты,
    // которые держат сетевые окна; чтение — один раз в процессе.
    private const val GATES_PREFS = "push_epoch_gates_v1"
    private val gatesLock = Any()
    @Volatile private var gatesLoaded = false
    @Volatile private var gateContext: Context? = null

    private fun loadGatesOnce(context: Context) {
        if (gatesLoaded) return
        synchronized(gatesLock) {
            if (gatesLoaded) return
            val app = context.applicationContext
            gateContext = app
            gatesLoaded = true
            try {
                val prefs = app.getSharedPreferences(GATES_PREFS, Context.MODE_PRIVATE)
                parseLongEntries(prefs.getString("lastOffer", null)).forEach { (id, at) -> lastOfferAtMs.putIfAbsent(id, at) }
                parseLongEntries(prefs.getString("lastRequest", null)).forEach { (id, at) -> lastRequestAtMs.putIfAbsent(id, at) }
                parseIntEntries(prefs.getString("unanswered", null)).forEach { (id, n) -> unansweredRequests.putIfAbsent(id, n) }
            } catch (e: Exception) {
                Log.w("PushEpochPublish", "epoch gates load failed", e)
            }
        }
    }

    private fun saveGates() {
        val app = gateContext ?: return
        try {
            app.getSharedPreferences(GATES_PREFS, Context.MODE_PRIVATE).edit()
                .putString("lastOffer", formatEntries(lastOfferAtMs))
                .putString("lastRequest", formatEntries(lastRequestAtMs))
                .putString("unanswered", formatIntEntries(unansweredRequests))
                .apply()
        } catch (e: Exception) {
            Log.w("PushEpochPublish", "epoch gates save failed", e)
        }
    }

    private fun formatEntries(map: Map<String, Long>): String =
        map.entries.take(512).joinToString(";") { "${it.key}|${it.value}" }


    private fun formatIntEntries(map: Map<String, Int>): String =
        map.entries.take(512).joinToString(";") { "${it.key}|${it.value}" }

    private fun parseLongEntries(raw: String?): List<Pair<String, Long>> =
        splitEntries(raw).mapNotNull { (id, value) -> value.toLongOrNull()?.let { id to it } }

    private fun parseIntEntries(raw: String?): List<Pair<String, Int>> =
        splitEntries(raw).mapNotNull { (id, value) -> value.toIntOrNull()?.let { id to it } }

    private fun splitEntries(raw: String?): List<Pair<String, String>> {
        if (raw.isNullOrBlank()) return emptyList()
        // Node id — pk_ + base64url без '+'/'/'/'|'/'', поэтому последний '|' — разделитель.
        return raw.split(';').mapNotNull { segment ->
            val cut = segment.lastIndexOf('|')
            if (cut <= 0 || cut == segment.lastIndex) null
            else segment.substring(0, cut) to segment.substring(cut + 1)
        }
    }

    /** Bounded per-pass quotas so large channels never flood the durable relay queue. */
    private const val MAX_UNANNOUNCED_OFFERS_PER_PASS = 48
    private const val MAX_REFRESH_OFFERS_PER_PASS = 8

    /** When this process last DELIVERED our epoch for a peer. */
    private val lastOfferAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Consecutive offers that reached no durable place for one peer.
     *
     * `announcedGeneration` is a local record of our own epoch, not proof the
     * peer received it. While it said "announced", the passive path skipped the
     * peer for six hours and the active path for fifteen minutes — including
     * after a failed send, because a failure never reset that record. The only
     * honest signal is "nothing durable exists", so failures here grow the
     * retry window instead of hiding the peer.
     */
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * Когда последний раз ПРОБОВАЛИ объявить эпоху, независимо от исхода.
     *
     * Отличие от [lastOfferAtMs] существенное. Прежний ограничитель ставился
     * только внутри успешного резолва — то есть при «регистрации нет», «привязки
     * нет», «служба недоступна» ограничителя не было ВООБЩЕ, и каждый сигнал
     * присутствия снова и снова читал журналы и ходил в резолвер доверия.
     * Отчёт `сервер1` (2026-11-21): «эпоха_своя: обычным_сообщением=1537» за
     * 1 ч 27 мин при «эпоха_чужая: повтор=449» — то есть анонс уходил в
     * холостую сотни раз, пока собеседник отвечал тем же.
     */
    private val lastAttemptAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Когда последний раз ПРОСИЛИ эпоху у собеседника (см. [requestEpoch]).
     *
     * Отдельная карта, а не сброс [lastOfferAtMs]: просьба — это тот же кадр,
     * но она не должна снимать ограничитель обычных объявлений, иначе ответ на
     * просьбу снова вызывает просьбу. Снимается только приходом эпохи.
     */
    private val lastRequestAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Shared background scope for non-blocking correspondent announcements. */
    private val publishScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Эпоха собеседника подтверждена: просить больше нечего.
     *
     * [fresh] = true только для НОВОЙ эпохи (переустановка, ротация). Повтор
     * той же эпохи НЕ снимает ограничители объявлений и пробуждений: отчёт
     * 2026-12-22 (`apu-diag/6`) — `эпоха_своя: обычным_сообщением=7694` при
     * `эпоха_чужая: повтор=7860`: каждое повторение сбрасывало backoff, анонс
     * уходил заново, собеседник отвечал тем же кадром — обмен замыкался в
     * кольцо, а кадры копились в очередях (300 своих ждали получателя,
     * 31 254 попытки пробуждения). Окно ПРОСЬБЫ снимает только НОВАЯ эпоха:
     * повтор старой
     * сборки приходит в каждом её сообщении и не должен открывать заново
     * просьбу, на которую собеседник уже ответил однажды.
     */
    internal fun notePeerEpochArrived(peerId: String, fresh: Boolean = true) {
        if (peerId.isBlank()) return
        PushWakePublish.noteEpochArrivedForWake(peerId)
        // Повтор уже известной эпохи окно просьбы НЕ открывает: отчёт server7 —
        // 13 722 повтора от старых сборок (эпоха едет в каждом их сообщении), и
        // каждый сбрасывал счётчик неотвеченных, снова разрешая просьбу.
        // Снимает окно только НОВАЯ эпоха — она и есть доказательство ответа.
        if (fresh) {
            lastRequestAtMs.remove(peerId)
            unansweredRequests.remove(peerId)
            failures.remove(peerId)
            lastAttemptAtMs.remove(peerId)
            saveGates()
        }
    }

    /**
     * A *new* epoch was applied, not a duplicate.
     *
     * The peer may have reinstalled the app or restored a different push
     * journal, so it no longer has the epoch we offered earlier. The passive
     * six-hour throttle must not leave it unable to address our mailbox until
     * that window expires. Clearing the offer/attempt marks is safe here:
     * `APPLIED` happens once per generation, while duplicates keep the normal
     * anti-loop behaviour of [notePeerEpochArrived].
     */
    internal fun notePeerEpochApplied(peerId: String) {
        if (peerId.isBlank()) return
        lastRequestAtMs.remove(peerId)
        unansweredRequests.remove(peerId)
        lastOfferAtMs.remove(peerId)
        lastAttemptAtMs.remove(peerId)
        failures.remove(peerId)
        saveGates()
    }

    /**
     * The epoch the peer offered us, used only to address its mailbox.
     *
     * Our own registration state cannot address the peer's mailbox: the route
     * is derived from the *receiver's* epoch. A missing/revoked record means
     * the mailbox path is unavailable, not that the offer must be dropped —
     * the caller still has the ordinary transport path.
     */
    private fun peerMailboxEpoch(
        shared: PushServiceLocator.Shared,
        pass: PushTrustResolver.Pass,
    ): PushEpochProtocol.State? = when (
        val stored = shared.journals.epochs.read(
            pass.localId,
            pass.peerId,
            pass.pinnedPeerBinding,
            pass.localBinding,
        )
    ) {
        is PushEpochStore.ReadResult.Found -> stored.state
        PushEpochStore.ReadResult.Missing,
        PushEpochStore.ReadResult.Unavailable -> null
    }

    /**
     * Offers our current registered epoch to [peerId] if, and only if, this peer
     * has a live pin and an accepted registration. Otherwise it does nothing: a
     * pin is never created here, and an unregistered epoch cannot be offered.
     */
    suspend fun noteCorrespondent(context: Context, peerId: String, passive: Boolean = false) {
        if (peerId.isBlank()) return
        loadGatesOnce(context)
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        val now = System.currentTimeMillis()
        // A failed attempt is not free: it reads two journals and the trust
        // resolver, so presence pulses must not repeat it without progress.
        if (!EpochOfferAttempts.due(lastAttemptAtMs[peerId] ?: 0L, failures[peerId] ?: 0, now)) return
        // An already delivered generation is not repeated on every presence
        // pulse. A generation that was never delivered anywhere is retried with
        // backoff even though `announcedGeneration` may still name it: that
        // record describes OUR epoch, not the peer's copy of it.
        if (passive && (lastOfferAtMs[peerId] ?: 0L) > 0L && (failures[peerId] ?: 0) == 0) return
        lastAttemptAtMs[peerId] = now
        try {
            val shared = PushServiceLocator.shared(app)
            shared.resolver.resolveForRegistration(peerId)?.use { pass ->
                val state = pass.registration ?: return@use
                if (state.phase != PushRegistrationState.Phase.ACTIVE || state.registeredAtMs <= 0) return@use
                val peerEpoch = peerMailboxEpoch(shared, pass)
                val mailbox = shared.epochs?.let { delivery ->
                    delivery.offer(
                        state, peerEpoch, peerId,
                        pass.localBinding, pass.pinnedPeerBinding, pass.localSecret,
                    )
                } ?: if (peerEpoch == null) PushEpochDelivery.Outcome.NoPeerEpoch else null
                val byMailbox = mailbox == PushEpochDelivery.Outcome.Handled ||
                    mailbox == PushEpochDelivery.Outcome.Stored
                // The mailbox path needs the PEER's epoch. Until this peer has
                // announced one, that path fails closed - and the ordinary
                // transport is then the only way to tell it our address. A stale
                // peer epoch fails the mailbox write the same way, while the
                // relay copy of the same frame still reaches the peer after it
                // returns from offline.
                //
                // The relay copy is the path that survives a multi-day absence:
                // it is sealed (so the core keeps it as durable correspondence
                // for a week) and is re-offered to the peer whenever it shows
                // up. The mailbox copy is server-side and needs the peer's own
                // epoch first, which is exactly what a reinstalled or long-away
                // peer has not given us yet.
                val byMessage = !byMailbox && announceOverTransport(app, peerId, state)
                if (byMailbox) {
                    // A server answer to our own write is proof the endpoint is
                    // reachable, and it is fresher than the startup probe that
                    // kept reading as an outage in the report.
                    PushDiagnostics.noteEndpoint(true)
                }
                if (byMailbox || byMessage) {
                    // A durable copy exists now: no need to repeat this
                    // generation until the next registration rotates it.
                    failures.remove(peerId)
                    lastOfferAtMs[peerId] = now
                    saveGates()
                    shared.journals.registrations.announced(
                        PushRegistrationStore.Participants(
                            pass.localId, pass.peerId, pass.localBinding, pass.pinnedPeerBinding,
                        ),
                        state.generation,
                    )
                }
                PushDiagnostics.noteEpochOffer(
                    overMessage = byMessage,
                    overMailbox = byMailbox,
                    blockedReason = if (byMailbox || byMessage) null else offerReason(mailbox),
                )
                if (!byMailbox && !byMessage) {
                    // Nothing durable anywhere: retry with growth. Without this
                    // counter a failed offer looked exactly like a delivered
                    // one, because `announcedGeneration` was written by an
                    // earlier epoch and never depended on this attempt.
                    failures[peerId] = ((failures[peerId] ?: 0) + 1).coerceAtMost(60)
                    diag("Epoch offer not accepted")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Never log the peer, the epoch or exception text.
            diag("Epoch offer failed")
        }
    }

    /**
     * Offers the epoch inside a sealed service text over the ordinary transport.
     *
     * The receiving phone opens the envelope, recognises the reserved
     * `APUTYP1|APUPUSH1|` family and stores the epoch before the text can reach a
     * chat, so this path adds no chat row, no notification and no ACK. It exists
     * because an epoch is only an address hint: without it the other phone has
     * nothing to wake us *with*, regardless of how healthy the mailbox is.
     */
    private suspend fun announceOverTransport(
        app: android.content.Context,
        peerId: String,
        state: PushRegistrationState.State,
    ): Boolean {
        val text = state.announcement() ?: return false
        // The ordinary message path is the only one that reaches a phone that is
        // asleep, offline or simply not directly connected: the core keeps the
        // frame in its relay queue and delivers it when the peer appears. A direct
        // payload needs a live channel - exactly what a sleeping phone does not
        // have - so it is only the last resort.
        //
        // The text goes in UNSEALED: `RustBridge.sendMessage` seals it itself and
        // a second envelope would reach the peer as sealed-sealed, fail the
        // reserved-family check and land in the chat as a broken message.
        // Group and channel members rarely share a 1:1 chat row, yet they still
        // need durable relay custody for sealed `APUPUSH1` offers when offline.
        // The wire `chat_id` slot is opaque to the core and quarantined before
        // any chat lookup on the receiver, so [peerId] (like `File HELLO`) is a
        // safe pipe-free fallback whenever no direct chat exists.
        val effectiveChatId = chatFor(app, peerId)
            ?: peerId.takeIf { com.vladimir.messenger.util.NodeIds.isNodeId(it) }
        if (effectiveChatId != null) {
            if (!com.vladimir.messenger.data.security.MessageSealer.canSeal(app, peerId)) {
                return false
            }
            val slotId = PUSH_WAKE_ID_PREFIX + java.util.UUID.nameUUIDFromBytes(
                "apu-push-epoch:$peerId:${state.generation}".toByteArray(Charsets.UTF_8),
            )
            val accepted = try {
                com.vladimir.messenger.data.RustBridge.sendMessage(
                    // Подсказка ядру: это пробуждение и адрес, самый важный
                    // класс трафика (см. `rust-core/src/network/traffic_priority.rs`).
                    // Детерминированный ID по (peerId, generation) исключает
                    // накопление дублей одного и того же поколения эпохи.
                    slotId,
                    effectiveChatId,
                    peerId,
                    text,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                diag("Epoch transport announce failed")
                return false
            }
            // `false` here means "not delivered by a direct channel", not "lost":
            // the core still owns the frame and relays it. Counting it as a
            // failure would send a second copy over the direct path every time.
            if (!accepted) diag("Epoch announce queued for relay")
            return com.vladimir.messenger.data.RustBridge.isRunningCached()
        }
        return try {
            com.vladimir.messenger.data.RustBridge.sendDirectPayload(peerId, text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Never log the peer, the epoch or exception text.
            diag("Epoch transport announce failed")
            false
        }
    }

    /** The direct chat with [peerId], or null when this pair has never talked. */
    private suspend fun chatFor(app: android.content.Context, peerId: String): String? = try {
        PushServiceLocator.shared(app).database.chatDao().getChatByContactId(peerId)?.id
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Никакой строки чата — значит обычный путь недоступен, и останется
        // только прямой кадр. Считаем это отдельно: иначе «эпоха не дошла»
        // выглядит одинаково и при отсутствии чата, и при мёртвом канале.
        PushDiagnostics.noteEpochNoChat()
        diag("Epoch announce chat lookup failed")
        null
    }

    /** Fixed name for the report; never a server response and never a host. */
    private fun offerReason(outcome: PushEpochDelivery.Outcome?): String = when (outcome) {
        null -> "no_mailbox"
        PushEpochDelivery.Outcome.Deferred -> "deferred"
        PushEpochDelivery.Outcome.NoPeerEpoch -> "no_peer_epoch"
        PushEpochDelivery.Outcome.NotReady -> "not_ready"
        PushEpochDelivery.Outcome.Throttled -> "throttled"
        PushEpochDelivery.Outcome.Failed -> "failed"
        else -> "no_text"
    }

    /**
     * After a successful (re)registration, tell every peer that has a live pin
     * about the epoch we just registered. A rotation is useless until the peer
     * learns the new one; without this a stale epoch would be silently used.
     *
     * A peer whose epoch we do not have yet will refuse the mailbox write, which
     * is reported as deferred, not as delivered.
     */
    suspend fun noteAllRegistered(context: Context) {
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        try {
            val (outcome, peers) = PushServiceLocator.targets(app)()
            if (outcome != PushTargets.Outcome.COMPLETED) return
            // Newly registered or rotated peers (`announcedGeneration < generation`)
            // always go first so group/channel members learn our address right away,
            // while periodic startup refreshes stay bounded on large rosters.
            val unannounced = ArrayList<String>()
            val announced = ArrayList<String>()
            val shared = PushServiceLocator.shared(app)
            for (peer in peers) {
                if (peer.peerId.isBlank()) continue
                val needsFirstOffer = shared.resolver.resolveForRegistration(peer.peerId)?.use { pass ->
                    val state = pass.registration
                    state != null &&
                        state.phase == PushRegistrationState.Phase.ACTIVE &&
                        state.registeredAtMs > 0 &&
                        state.announcedGeneration < state.generation
                } ?: false
                if (needsFirstOffer) unannounced.add(peer.peerId) else announced.add(peer.peerId)
            }
            for (peerId in unannounced.take(MAX_UNANNOUNCED_OFFERS_PER_PASS)) {
                noteCorrespondent(app, peerId)
            }
            for (peerId in announced.take(MAX_REFRESH_OFFERS_PER_PASS)) {
                noteCorrespondent(app, peerId, passive = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            diag("Epoch announcement pass failed")
        }
    }

    /**
     * Tells every live peer that this epoch must no longer be used, after the
     * route was revoked. A peer that keeps the old offer would keep writing into
     * a mailbox whose row the server just removed, so the revoke has to travel
     * the same way the offer did.
     *
     * A failed revoke announcement is not a failed local revocation: the local
     * index is already cleared and the server operation already happened.
     */
    suspend fun noteRevoked(context: Context, peerId: String) {
        if (peerId.isBlank()) return
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        try {
            val shared = PushServiceLocator.shared(app)
            val delivery = shared.epochs ?: return
            shared.resolver.resolveForRegistration(peerId)?.use { pass ->
                val state = pass.registration ?: return@use
                if (state.phase != PushRegistrationState.Phase.REVOKING &&
                    state.phase != PushRegistrationState.Phase.REVOKED
                ) {
                    diag("Epoch revoke skipped: the record is not revoking")
                    return@use
                }
                val peerEpoch = peerMailboxEpoch(shared, pass)
                when (delivery.revoke(state, peerEpoch, peerId, pass.localBinding, pass.pinnedPeerBinding, pass.localSecret)) {
                    PushEpochDelivery.Outcome.Handled,
                    PushEpochDelivery.Outcome.Stored -> Unit
                    else -> diag("Epoch revoke not accepted")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            diag("Epoch revoke failed")
        }
    }

    /**
     * Non-suspending variant for transport wrappers: it only starts the offer on
     * a background scope when the gate is open, so a caller on a hot path never
     * waits for the network and never sees its failure.
     */
    fun noteCorrespondentIfEnabled(context: Context, peerId: String, passive: Boolean = false) {
        if (peerId.isBlank()) return
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        publishScope.launch {
            noteCorrespondent(app, peerId, passive = passive)
        }
    }

    /**
     * Просим собеседника прислать эпоху — тем же кадром, что и обычное
     * объявление, но вне пятиминутного расписания.
     *
     * Зачем отдельный вход. Пока эпохи нет, пробуждение некуда отправить, и
     * каждые 15 секунд повторялась одна и та же пустая попытка. Вместо этого
     * телефон один раз просит (наша эпоха + новая сборка собеседника отвечает
     * своей), а повторные попытки уходят в редкий фон.
     *
     * Просьба — такой же кадр, как обычное объявление, и ограничитель у неё
     * тот же по смыслу, но со своим окном на пару.
     *
     * Первое ограничение (до 2026-12-04).
     *
     * Отчёт владельца на v11.74.560 (CUBOT KINGKONG 9, 1 ч 16 мин):
     * `просьб_об_эпохе=421`, `эпоха_чужая: повтор=926`, `эпоха_своя:
     * обычным_сообщением=1743`, `пробуждения=2314` и последнее —
     * `no_peer_epoch`. Читается это однозначно: семь собеседников из восьми
     * эпоху присылали, но каждое исчерпание паузы пробуждения стирало её
     * (`lastAttemptAtMs.remove`) и просило заново — 421 раз за час. Собеседник
     * отвечал тем же кадром (повтор), мы отвечали на него своим — и круг
     * замыкался сам на себя.
     *
     * Поэтому окно просьбы отдельное и короткое наружу, но не сбрасываемое:
     * одна просьба на пару за [EPOCH_REQUEST_INTERVAL_MS]. Эпоха, которая уже
     * пришла, снимает окно через [PushWakePublish.notePeerEpochLearned], так
     * что настоящий ответ не ждёт ни минуты.
     *
     * И всё же этого не хватило. Отчёт 2026-12-04 (17 ч 26 мин, 11 маршрутов):
     * `просьб_об_эпохе=1084`, `эпоха_чужая: повтор=2177`, `эпоха_своя:
     * обычным_сообщением=2277` — окно работало, но каждая просьба СНОВА была
     * кадром объявления, то есть добавляла durable-копию в relay-очередь.
     * Две тысячи кадров при семи известных эпохах — это не доставка адреса, а
     * встречные копии. Теперь после [EpochRequestGate.MAX_REQUESTS_PER_PAIR]
     * просьб пара больше не просится: адрес уже ушёл, ждём собеседника, а не
     * повторяем кадр.
     */
    suspend fun requestEpoch(context: Context, peerId: String) {
        if (peerId.isBlank()) return
        loadGatesOnce(context)
        val now = System.currentTimeMillis()
        val previous = lastRequestAtMs[peerId] ?: 0L
        val unanswered = unansweredRequests[peerId] ?: 0
        val window = EpochRequestGate.requestWindowMs(unanswered, EPOCH_REQUEST_INTERVAL_MS)
        when (EpochRequestGate.decide(previous, now, window)) {
            EpochRequestGate.Verdict.ALLOW -> Unit
            EpochRequestGate.Verdict.THROTTLE -> {
                // Видимая часть ограничителя: снаружи он иначе выглядит просто
                // как «просьб стало меньше», и проверить его по отчёту нельзя.
                PushDiagnostics.noteEpochRequestThrottled()
                return
            }
            EpochRequestGate.Verdict.CLOCK_WENT_BACK -> {
                // Часы ушли назад (смена пояса, первая синхронизация): не просим
                // и сдвигаем отсчёт, чтобы скачок не открывал окно настежь.
                lastRequestAtMs[peerId] = now
                saveGates()
                PushDiagnostics.noteEpochRequestThrottled()
                return
            }
        }
        lastRequestAtMs[peerId] = now
        if (unansweredRequests.size >= 512) unansweredRequests.clear()
        val attempts = (unanswered + 1).coerceAtMost(8)
        unansweredRequests[peerId] = attempts
        // После третьей просьбы нового не узнаём: собеседник не ответил, а
        // кадр-просьба уже ушёл к нему durable-копией (её подхватит любой
        // возврат в сеть). Повторять на каждое исчерпание паузы нельзя — иначе
        // счётчик просьб растёт, а адреса у нас так и нет (отчёт 2026-12-04:
        // `просьб_об_эпохе=1084` при `эпох_собеседников=7` из 11 маршрутов).
        if (!EpochRequestGate.shouldAsk(attempts)) {
            failures[peerId] = (failures[peerId] ?: 0).coerceAtLeast(attempts)
            lastAttemptAtMs[peerId] = now
            saveGates()
            PushDiagnostics.noteEpochRequestThrottled()
            return
        }
        saveGates()
        // Просьба и есть объявление, поэтому кадр уходит немедленно; отметку
        // попытки поставит сам `noteCorrespondent` (иначе проверка `due`
        // увидела бы «только что пробовали» и не отправила бы ничего).
        noteCorrespondent(context, peerId)
    }

    private fun diag(message: String) {
        Logger.getLogger("PushEpochPublish").fine(message)
    }
}
