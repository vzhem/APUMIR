package com.vladimir.messenger.data.rank

import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.ContactDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.referral.ReferralRankStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Отправка своего ранга собеседникам (решение владельца 2026-10-07).
 *
 * Старый ранг для собеседников считается по шкале сердечек/приглашений/промокода;
 * локальный бонус питомца в существующий пакет не включается. Узел раз в неделю (или
 * сразу, когда эта передаваемая шкала изменилась) рассылает короткий конверт
 * [RankWire] тем, с кем
 * у него есть чат. Приёмник поглощает конверт до истории чата — на той стороне
 * появляется только знак VIP у имени.
 *
 * Почему рассылка, а не ответ на сообщение: ранг мог измениться, пока человек
 * никому не писал, а собеседник должен увидеть знак при первой же возможности.
 * Офлайн-доставку берёт на себя ядро (durable-очередь), поэтому «отправить всем»
 * не требует, чтобы все были в сети.
 *
 * Кому уходит ранг: контактам и участникам своих групп и каналов. В группе и
 * канале ранг берётся не из переписки — там собеседник может быть незнакомым
 * узлом, и единственный источник сведений о нём — его собственный конверт.
 * Ранг уходит в обёртке «печатает…» (см. [RankWire.WRAPPER]), поэтому телефоны
 * на старых сборках не покажут служебную строку и не разбудят уведомление.
 *
 * Частоту ограничивает [RankBroadcastPrefs]: без этого каждая перерисовка
 * главного экрана слала бы пакет каждому контакту.
 */
@Singleton
class PeerRankBroadcaster @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contactDao: ContactDao,
    private val chatDao: ChatDao,
    /** Участники групп и каналов: им ранг нужен не меньше, чем контактам. */
    private val groupDao: GroupDao,
) {

    /**
     * Разослать свой ранг, если это нужно: ранг изменился с прошлой рассылки или
     * прошла неделя с неё. Вызывать можно часто — решение о самой отправке здесь.
     *
     * @return сколько пакетов реально ушло транспортом; 0 — рассылка не нужна
     *   или её не удалось начать.
     */
    suspend fun broadcastIfNeeded(nowMs: Long = System.currentTimeMillis()): Int =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val own = RankWire.canonicalNodeId(RustBridge.nodeId())
            if (own == null) {
                Log.i(TAG, "broadcast skipped: own node id unavailable")
                return@withContext 0
            }
            val qualified = ReferralRankStore.rankUnitsWithoutPet(app)
            if (!RankBroadcastPrefs.shouldBroadcast(app, qualified, nowMs)) {
                return@withContext 0
            }
            if (!com.vladimir.messenger.service.OutgoingPiggybackCoordinator.isAuxiliaryWindowActive(nowMs)) {
                com.vladimir.messenger.service.OutgoingPiggybackCoordinator.markDirty(nowMs)
                return@withContext 0
            }

            val envelope = RankWire.build(own, qualified, nowMs)
            if (envelope == null) {
                Log.w(TAG, "broadcast skipped: envelope not built")
                return@withContext 0
            }

            // Кому уходит ранг: контакты (у них есть личная переписка, и знак
            // виден в списке чатов) и участники моих групп и каналов (владелец
            // 2026-10-07: «VIP должно быть видно везде, и в группах, и в
            // каналах»). Один человек получает один пакет: узлы в наборе.
            val targets = linkedMapOf<String, String>() // узел -> адрес переписки

            val contactIds = runCatching { contactDao.allIds() }.getOrDefault(emptyList())
            for (contactId in contactIds) {
                val canonical = RankWire.canonicalNodeId(contactId) ?: continue
                if (canonical == own) continue
                // Чат нужен ядру как адрес переписки: без него адресовать
                // сообщение нечем.
                val chatId = runCatching { chatDao.getChatByContactId(contactId)?.id }
                    .getOrNull() ?: continue
                targets[canonical] = chatId
            }

            val groups = runCatching {
                groupDao.getGroups() + groupDao.getChannels()
            }.getOrDefault(emptyList())
            for (group in groups) {
                val members = runCatching { groupDao.getMembers(group.id) }
                    .getOrDefault(emptyList())
                for (member in members) {
                    if (member.isBanned) continue
                    val canonical = RankWire.canonicalNodeId(member.nodeId) ?: continue
                    if (canonical == own) continue
                    // Контакт уже получил адрес личного чата: не переписываем.
                    targets.putIfAbsent(canonical, group.id)
                }
            }

            var sent = 0
            val weekBucket = nowMs / (7L * 24 * 3_600_000L)
            for ((target, chatId) in targets) {
                val ok = runCatching {
                    RustBridge.sendMessage(
                        "peer-rank-bcast:$qualified:$weekBucket",
                        chatId,
                        target,
                        envelope,
                    )
                }.getOrDefault(false)
                if (ok) sent += 1
            }

            // Отметку ставим даже при нуле доставок: ядро кладёт пакеты в
            // офлайн-очередь, поэтому «сейчас никого нет в сети» не повод
            // долбить рассылкой на каждой перерисовке экрана.
            RankBroadcastPrefs.markBroadcast(app, qualified, nowMs)
            Log.i(
                TAG,
                "rank broadcast: $sent of ${targets.size} peers " +
                    "(${contactIds.size} contacts, ${groups.size} groups), rank=$qualified",
            )
            sent
        }

    /**
     * Свой ранг одному адресату прямо сейчас (ответ на его запрос
     * [RankWire.isRankRequest]). Недельный ограничитель рассылки здесь не
     * действует: человек спросил - отвечаем, но не чаще раза в час одному.
     */
    suspend fun sendRankTo(peerId: String): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val own = RankWire.canonicalNodeId(RustBridge.nodeId()) ?: return@withContext false
        val peer = RankWire.canonicalNodeId(peerId) ?: return@withContext false
        if (peer == own) return@withContext false
        val prefs = app.getSharedPreferences(REPLY_PREFS, Context.MODE_PRIVATE)
        val key = "reply_" + peer.hashCode()
        val nowMs = System.currentTimeMillis()
        if (nowMs - prefs.getLong(key, 0L) < REPLY_MIN_INTERVAL_MS) return@withContext false
        val chatId = resolveChatId(peerId) ?: return@withContext false
        val qualified = ReferralRankStore.rankUnitsWithoutPet(app)
        val envelope = RankWire.build(own, qualified, nowMs)
            ?: return@withContext false
        // Как и в [requestRank]: false от ядра означает «уйдёт из офлайн-очереди»,
        // а не «не дошло». Раньше ответ на запрос считался неудачным и
        // повторялся на каждый запрос, но собеседник при этом ждал рассылку.
        val hourBucket = nowMs / REPLY_MIN_INTERVAL_MS
        val sent = runCatching {
            RustBridge.sendMessage("peer-rank-reply:$qualified:$hourBucket", chatId, peer, envelope)
        }
        if (sent.getOrNull() == true) {
            prefs.edit().putLong(key, nowMs).apply()
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics
                .record("rank", "свой ранг отправлен собеседнику по его запросу")
            return@withContext true
        }
        if (sent.isSuccess) {
            prefs.edit().putLong(key, nowMs).apply()
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics
                .record("rank", "свой ранг поставлен в очередь ядра для собеседника")
            return@withContext true
        }
        sent.exceptionOrNull()?.let { e ->
            Log.w(TAG, "rank reply to $peer failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        false
    }

    /**
     * Попросить ранг у абонента, чей ранг мы ещё не знаем. Не чаще раза в
     * сутки одному: запрос дешёвый, но долбить незачем - ответ и так ляжет
     * в таблицу при первом же появлении абонента.
     */
    suspend fun requestRank(peerId: String): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val own = RankWire.canonicalNodeId(RustBridge.nodeId()) ?: return@withContext false
        val peer = RankWire.canonicalNodeId(peerId) ?: return@withContext false
        if (peer == own) return@withContext false
        val prefs = app.getSharedPreferences(REPLY_PREFS, Context.MODE_PRIVATE)
        val key = "ask_" + peer.hashCode()
        val nowMs = System.currentTimeMillis()
        if (!com.vladimir.messenger.service.OutgoingPiggybackCoordinator.isAuxiliaryWindowActive(nowMs)) {
            return@withContext false
        }
        if (nowMs - prefs.getLong(key, 0L) < REQUEST_MIN_INTERVAL_MS) {
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics
                .noteRankRefusal(com.vladimir.messenger.data.diagnostics.TransferDiagnostics.RankRefusalReason.GATE_DAILY)
            return@withContext false
        }
        val chatId = resolveChatId(peerId)
        if (chatId == null) {
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics
                .noteRankRefusal(com.vladimir.messenger.data.diagnostics.TransferDiagnostics.RankRefusalReason.NO_CHAT)
            return@withContext false
        }
        // Три исхода, а не два. `RustBridge.sendMessage` сообщает только
        // «доставлено напрямую сейчас»; письмо, положенное в офлайн-очередь
        // ядра, тоже уйдёт - как только собеседник появится. Пока этот случай
        // считался провалом, отметка «уже спрашивали» не ставилась, и запрос
        // либо молча повторялся, либо (на спокойном экране) больше не
        // отправлялся вовсе - знак VIP так и не появлялся. Теперь онемевшая
        // доставка запоминается отдельно и повторяется через [REQUEST_RETRY_MS],
        // а не через сутки.
        val retryBucket = nowMs / REQUEST_RETRY_MS
        val sent = runCatching {
            RustBridge.sendMessage(
                "peer-rank-req:$retryBucket", chatId, peer, RankWire.buildRankRequest(),
            )
        }
        val ok = sent.getOrDefault(false)
        sent.exceptionOrNull()?.let { e ->
            Log.w(TAG, "rank request to $peer failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        if (ok) {
            prefs.edit().putLong(key, nowMs).apply()
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics
                .record("rank", "запрос ранга отправлен собеседнику")
            Log.i(TAG, "rank requested from $peer: direct")
            return@withContext true
        }
        if (sent.isSuccess) {
            // Ядро приняло пакет и держит его в офлайн-очереди - это не отказ.
            prefs.edit().putLong(key, nowMs - REQUEST_MIN_INTERVAL_MS + REQUEST_RETRY_MS).apply()
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics
                .record("rank", "запрос ранга поставлен в очередь ядра: собеседник сейчас не в прямой связи")
            Log.i(TAG, "rank requested from $peer: queued for delivery")
            return@withContext true
        }
        // Отказ называется точно: гейт, отсутствие чата или отказ ядра —
        // строку пишет сама noteRankRefusal.
        com.vladimir.messenger.data.diagnostics.TransferDiagnostics
            .noteRankRefusal(com.vladimir.messenger.data.diagnostics.TransferDiagnostics.RankRefusalReason.NO_OWN_NODE)
        false
    }

    /**
     * Чат с абонентом: адрес в таблице чатов может храниться и в исходной
     * форме, и канонической (pk_-узел в нижнем регистре) - пробуем обе,
     * иначе запрос/ответ ранга молча не уходил части контактов.
     */
    private suspend fun resolveChatId(peerRaw: String): String? {
        val candidates = listOf(peerRaw, RankWire.canonicalNodeId(peerRaw))
            .filterNotNull().distinct()
        for (candidate in candidates) {
            val id = runCatching { chatDao.getChatByContactId(candidate)?.id }.getOrNull()
            if (id != null) return id
        }
        return null
    }

    private companion object {
        const val TAG = "PeerRank"
        const val REPLY_PREFS = "apu_peer_rank_requests"
        const val REPLY_MIN_INTERVAL_MS = 3_600_000L
        const val REQUEST_MIN_INTERVAL_MS = 24L * 3_600_000L

        /**
         * Повтор запроса, который лёг в офлайн-очередь ядра: через 10 минут он
         * попробует прямую связь ещё раз. Раньше такой запрос считался
         * неудачным и повторялся на каждой перерисовке экрана, а на спокойном
         * экране не повторялся вовсе.
         */
        const val REQUEST_RETRY_MS = 10L * 60_000L
    }
}

/**
 * Память о последней рассылке ранга: чтобы не слать один и тот же ранг по кругу.
 *
 * Хранится в обычных настройках приложения: это не секрет и не история, а
 * служебная отметка «когда и с каким рангом рассылали».
 */
internal object RankBroadcastPrefs {

    private const val PREFS = "apu_peer_rank_broadcast"
    private const val KEY_QUALIFIED = "last_qualified"
    private const val KEY_AT_MS = "last_at_ms"

    /** Раз в неделю повторяем даже без изменений: собеседник мог переустановить APU. */
    private const val REFRESH_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

    fun shouldBroadcast(context: Context, qualified: Int, nowMs: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastQualified = prefs.getInt(KEY_QUALIFIED, -1)
        val lastAt = prefs.getLong(KEY_AT_MS, 0L)
        if (lastQualified != qualified) return true
        return nowMs - lastAt >= REFRESH_INTERVAL_MS
    }

    fun markBroadcast(context: Context, qualified: Int, nowMs: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_QUALIFIED, qualified)
            .putLong(KEY_AT_MS, nowMs)
            .apply()
    }
}
