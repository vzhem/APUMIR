package com.vladimir.messenger.data.heartgame

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.local.dao.ContactDao
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.rank.RankWire
import com.vladimir.messenger.data.security.IdentitySigningKeyStore
import com.vladimir.messenger.ui.theme.UsernameHolder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Рассылка подписанных записей сердечек. Синхронизация не зависит от того, включена ли игра:
 * таблица лидеров должна сходиться у всех. Частоту и «свободность телефона» решает [HeartSyncPolicy].
 * Периодический вызов [broadcastIfNeeded] ведёт CoreServerService; [syncWithNewcomer] — при появлении контакта в сети.
 */
@Singleton
class HeartGameNetwork @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contacts: ContactDao,
    private val chats: ChatDao,
    private val groups: GroupDao,
) {
    private val sendLock = Mutex()
    private val receiveLock = Mutex()
    private var window = 0L
    private var received = 0

    /** Итог ручного обновления кнопкой «Обновить» в настройках игры. */
    data class RefreshResult(
        /** Сеть готова и запись подписана. */
        val ready: Boolean,
        /** Сколько собеседников сейчас видны онлайн. */
        val online: Int = 0,
        /** Скольким собеседникам вообще можно отправить (все личные чаты). */
        val targets: Int = 0,
        /** Скольким отправлена своя запись счёта. */
        val sentScore: Int = 0,
        /** Скольким отправлен запрос их счёта. */
        val sentRequests: Int = 0,
    )

    suspend fun routeIncoming(text: String): Boolean = routeIncoming("", text)

    suspend fun routeIncoming(senderId: String, text: String): Boolean {
        if (text.startsWith(HeartGameWire.REQUEST_PREFIX)) {
            handleScoreRequest(senderId, text)
            return true
        }
        if (!text.startsWith(HeartGameWire.PREFIX)) return false
        if (text.length > HeartGameWire.MAX_PACKET) return true
        withContext(Dispatchers.IO) {
            receiveLock.withLock {
                val now = SystemClock.elapsedRealtime()
                if (now - window >= 60_000) { window = now; received = 0 }
                if (++received > 60) return@withLock
                val id = HeartGameStore.ownId() ?: return@withLock
                val rows = text.removePrefix(HeartGameWire.PREFIX).split('\n')
                if (rows.size > HeartGameWire.MAX_RECORDS) return@withLock
                val verified = rows.mapNotNull { HeartGameWire.verify(it, System.currentTimeMillis()) { binding ->
                    uniffi.p2p_core.verifyIdentitySigningBinding(binding)
                } }
                HeartGameStore.merge(context, id, verified)
            }
        }
        return true
    }

    /** Общая рассылка раз в [HeartSyncPolicy.SYNC_INTERVAL_MS] всем контактам и участникам групп. */
    suspend fun broadcastIfNeeded(nowMs: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        if (!com.vladimir.messenger.service.OutgoingPiggybackCoordinator.isAuxiliaryWindowActive(nowMs)) return@withContext 0
        sendLock.withLock {
            if (!HeartSyncPolicy.isDue(HeartSyncPrefs.lastGlobal(context), nowMs, HeartSyncPolicy.intervalMs(com.vladimir.messenger.data.swarm.ServerMode.isEnabled(context)))) return@withLock 0
            if (!canSendNow()) return@withLock 0
            val id = HeartGameStore.ownId() ?: return@withLock 0
            val envelope = buildEnvelope(id, nowMs) ?: return@withLock 0
            // Отметку ставим до отправки и при нуле доставок: офлайн-очередь ядра сама доставит позже.
            HeartSyncPrefs.markGlobal(context, nowMs)
            val targets = allTargets(id).entries.shuffled().take(MAX_TARGETS_PER_ROUND)
            deliver(id, envelope, targets.map { it.key to it.value })
        }
    }

    /** Точечная отправка новенькому, который только что появился в сети. Антиспам — в [HeartSyncPolicy]. */
    suspend fun syncWithNewcomer(contactId: String, nowMs: Long = System.currentTimeMillis()): Int =
        withContext(Dispatchers.IO) {
            if (!com.vladimir.messenger.service.OutgoingPiggybackCoordinator.isAuxiliaryWindowActive(nowMs)) return@withContext 0
            sendLock.withLock {
                val peerLast = HeartSyncPrefs.lastPeer(context, contactId)
                val lastNewcomer = HeartSyncPrefs.lastNewcomer(context)
                if (!HeartSyncPolicy.newcomerAllowed(peerLast, lastNewcomer, nowMs, HeartSyncPolicy.intervalMs(com.vladimir.messenger.data.swarm.ServerMode.isEnabled(context)), if (com.vladimir.messenger.data.swarm.ServerMode.isEnabled(context)) HeartSyncPolicy.NEWCOMER_MIN_GAP_MS else HeartSyncPolicy.CLIENT_SYNC_INTERVAL_MS)) return@withLock 0
                if (!canSendNow()) return@withLock 0
                val id = HeartGameStore.ownId() ?: return@withLock 0
                val node = RankWire.canonicalNodeId(contactId) ?: return@withLock 0
                if (node == id) return@withLock 0
                val chat = chats.getChatByContactId(contactId)?.id ?: return@withLock 0
                val envelope = buildEnvelope(id, nowMs) ?: return@withLock 0
                HeartSyncPrefs.markNewcomer(context, nowMs)
                HeartSyncPrefs.markPeer(context, contactId, nowMs)
                deliver(id, envelope, listOf(node to chat))
            }
        }

    /**
     * Ручное обновление кнопкой «Обновить»: всем, кто СЕЙЧАС виден онлайн, уходит своя
     * подписанная запись счёта и запрос их счёта. Периодическая политика (6 часов,
     * «телефон свободен») здесь не применяется — человек нажал кнопку сам.
     * «Виден онлайн» = личный чат с включённым присутствием собеседника.
     */
    suspend fun refreshWithOnlinePeers(nowMs: Long = System.currentTimeMillis()): RefreshResult =
        withContext(Dispatchers.IO) {
            sendLock.withLock {
                if (!com.vladimir.messenger.service.CoreStatus.ready.value)
                    return@withLock RefreshResult(false)
                val id = HeartGameStore.ownId() ?: return@withLock RefreshResult(false)
                // Шлём не только «видимым онлайн»: пометка присутствия может
                // отставать или не выставиться, а ядро само доставит пакет,
                // когда собеседник появится. Так «Обновить» работает всегда.
                val targets = directTargets(id)
                val online = onlineTargets(id).size
                val envelope = buildEnvelope(id, nowMs)
                    ?: return@withLock RefreshResult(false, online, targets.size)
                var sentScore = 0
                var sentRequests = 0
                val request = HeartGameWire.buildRequest(id, nowMs)
                for ((node, chat) in targets) {
                    currentCoroutineContext().ensureActive()
                    if (HeartGameStore.ownId() != id) break
                    if (runCatching {
                            RustBridge.sendMessage(UUID.randomUUID().toString(), chat, node, envelope)
                        }.getOrDefault(false)) sentScore++
                    if (runCatching {
                            RustBridge.sendMessage(UUID.randomUUID().toString(), chat, node, request)
                        }.getOrDefault(false)) sentRequests++
                    HeartSyncPrefs.markPeer(context, node, nowMs)
                }
                if (targets.isNotEmpty()) HeartSyncPrefs.markGlobal(context, nowMs)
                RefreshResult(true, online, targets.size, sentScore, sentRequests)
            }
        }

    /** Ответ на ручной запрос счёта: своя подписанная запись — только запросившему
     *  и не чаще раза в минуту на узел. Отправитель сверяется с узлом из запроса. */
    private suspend fun handleScoreRequest(senderId: String, text: String) {
        withContext(Dispatchers.IO) {
            sendLock.withLock {
                val nowMs = System.currentTimeMillis()
                val claimed = HeartGameWire.parseRequest(text, nowMs) ?: return@withLock
                val senderNode = RankWire.canonicalNodeId(senderId) ?: return@withLock
                if (claimed != senderNode) return@withLock
                val last = HeartSyncPrefs.lastRequestResponse(context, senderId)
                if (last > 0 && nowMs - last < REQUEST_RESPONSE_MIN_GAP_MS) return@withLock
                if (!com.vladimir.messenger.service.CoreStatus.ready.value) return@withLock
                val id = HeartGameStore.ownId() ?: return@withLock
                if (senderNode == id) return@withLock
                val chat = directChatFor(senderId, senderNode) ?: return@withLock
                val envelope = buildEnvelope(id, nowMs) ?: return@withLock
                HeartSyncPrefs.markRequestResponse(context, senderId, nowMs)
                deliver(id, envelope, listOf(senderNode to chat))
            }
        }
    }

    /** Личные чаты, где собеседник сейчас виден онлайн: узел -> адрес переписки. */
    private suspend fun onlineTargets(id: String): Map<String, String> {
        val targets = linkedMapOf<String, String>()
        for (contact in contacts.allIds()) {
            val node = RankWire.canonicalNodeId(contact) ?: continue
            val chat = chats.getChatByContactId(contact) ?: continue
            if (chat.isContactOnline) targets[node] = chat.id
        }
        targets.remove(id)
        return targets
    }

    /** Все личные чаты собеседников (онлайн или нет): узел -> адрес переписки. */
    private suspend fun directTargets(id: String): Map<String, String> {
        val targets = linkedMapOf<String, String>()
        for (contact in contacts.allIds()) {
            val node = RankWire.canonicalNodeId(contact) ?: continue
            val chat = chats.getChatByContactId(contact) ?: continue
            targets[node] = chat.id
        }
        targets.remove(id)
        return targets
    }

    /**
     * Личный чат по отправителю пакета: отправитель может прийти как id
     * контакта, так и каноническим узлом — пробуем оба, иначе ответ на
     * запрос счёта молча терялся и таблица не сходилась.
     */
    private suspend fun directChatFor(senderId: String, senderNode: String): String? {
        chats.getChatByContactId(senderId)?.id?.let { return it }
        for (contact in contacts.allIds()) {
            if (RankWire.canonicalNodeId(contact) == senderNode) {
                chats.getChatByContactId(contact)?.id?.let { return it }
            }
        }
        return null
    }

    /** Ядро поднято, есть подпись, и телефон не занят другой работой. */
    private fun canSendNow(): Boolean {
        if (!com.vladimir.messenger.service.CoreStatus.ready.value) return false
        if (IdentitySigningKeyStore.existingVerifiedBinding(context) == null) return false
        val busy = runCatching {
            RuntimeDiagnostics.snapshot(context).operations.associate { it.operation to it.inFlight }
        }.getOrNull()
        val powerSave = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode ?: false
        // Диагностика недоступна — не повод молчать вечно: считаем телефон свободным.
        val free = HeartSyncPolicy.isPhoneFree(powerSave, busy?.let { HeartSyncPolicy.busyInFlight(it) } ?: 0)
        if (!free) Log.i(TAG, "heart sync postponed: phone busy or power save")
        return free
    }

    private suspend fun buildEnvelope(id: String, nowMs: Long): String? {
        val binding = IdentitySigningKeyStore.existingVerifiedBinding(context) ?: return null
        // Имя уходит подписанным, и пустым оно быть не должно: получатель видит
        // результат с сердечками и не понимает, чей он (жалоба владельца
        // 29.10.2026). Порядок: @ник, затем имя профиля (display_name) — оно
        // есть и у тех, кто @ник не задавал; короткое обозначение узла только
        // когда не задано ни то, ни другое (жалоба владельца 03.11.2026: в
        // лидерах «вместо ника pk_...»).
        val name = (UsernameHolder.name.value?.trim()?.takeIf { it.isNotEmpty() }
            ?: context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
                .getString(PROFILE_NAME_KEY, null)?.trim()?.takeIf { it.isNotEmpty() })
            ?.take(48)
            ?: HeartGameWire.shortNodeName(id)
        val own = IdentitySigningKeyStore.withSeed(context) { seed ->
            HeartGameWire.sign(binding, seed, HeartGameStore.score(context, id), nowMs, name)
        }
        // Do not advertise under a stale signing identity after account switching.
        if (HeartGameWire.verify(own, nowMs) { uniffi.p2p_core.verifyIdentitySigningBinding(it) }?.nodeId != id) return null
        val board = HeartGameStore.board(context, id)
        val rows = listOf(own) + board.shuffled().take(4).map { it.record }
        return HeartGameWire.PREFIX + rows.joinToString("\n")
    }

    private suspend fun allTargets(id: String): Map<String, String> {
        val targets = linkedMapOf<String, String>() // узел -> адрес переписки
        for (contact in contacts.allIds()) {
            val node = RankWire.canonicalNodeId(contact) ?: continue
            val chat = chats.getChatByContactId(contact)?.id ?: continue
            targets[node] = chat
        }
        for (group in groups.getGroups() + groups.getChannels()) {
            for (member in groups.getMembers(group.id)) {
                if (!member.isBanned) RankWire.canonicalNodeId(member.nodeId)?.let { targets.putIfAbsent(it, group.id) }
            }
        }
        targets.remove(id)
        return targets
    }

    private suspend fun deliver(id: String, envelope: String, targets: List<Pair<String, String>>): Int {
        var sent = 0
        for ((target, chat) in targets) {
            currentCoroutineContext().ensureActive()
            if (HeartGameStore.ownId() != id) break
            if (runCatching { RustBridge.sendMessage(UUID.randomUUID().toString(), chat, target, envelope) }.getOrDefault(false)) sent++
        }
        return sent
    }

    private companion object {
        const val TAG = "HeartSync"
        /** Профиль владельца: тот же файл и ключ, что у OwnInvite/GroupsModule. */
        const val PROFILE_PREFS = "p2p_prefs"
        const val PROFILE_NAME_KEY = "display_name"
        /** Потолок адресатов за один раунд; при большом списке выборка случайная и со временем покрывает всех. */
        const val MAX_TARGETS_PER_ROUND = 32
        /** Не отвечать одному узлу на ручные запросы счёта чаще раза в минуту. */
        const val REQUEST_RESPONSE_MIN_GAP_MS = 60_000L
    }
}
