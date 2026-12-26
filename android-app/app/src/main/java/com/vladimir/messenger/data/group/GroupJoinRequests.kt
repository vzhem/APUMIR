package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Заявки на вступление - вынесены из [GroupRepository] (аудит 2026-10-26,
 * п. 4.1).
 *
 * Заявка живёт дольше одного пакета: телефон хранит её в очереди
 * ([GroupJoinOutbox]) и в истории «Мои заявки» ([MyJoinRequestStore]),
 * досылает, пока владелец не ответит, а решение разносится по рою так, чтобы
 * каждый телефон применил его ровно один раз. Здесь вся эта жизнь: отправка,
 * повтор, снятие, решения и ответ на «решена ли моя заявка».
 *
 * Состав и решение меняются вместе в Room, затем [admit] рассылает состояние.
 */
internal class GroupJoinRequests(
    private val groupDao: GroupDao,
    private val joinOutbox: GroupJoinOutbox?,
    private val myJoinStore: MyJoinRequestStore?,
    private val clock: () -> Long,
    private val myNodeId: () -> String?,
    private val myName: () -> String,
    private val backgroundScope: CoroutineScope,
    private val deliver: suspend (groupId: String, envelope: String, recipients: List<String>) -> Unit,
    private val admit: suspend (group: GroupEntity, nodeId: String, stamp: Long) -> Unit,
    private val noteLimit: Int,
) {

    private val ownRequests = Mutex()

    /**
     * Заявка на вступление: сначала в очередь телефона, потом первая попытка.
     * Неудачная попытка не теряет заявку - помпа повторит её, когда адресат
     * появится в сети (или через рой соседей).
     */
    suspend fun sendJoinRequestDurable(
        groupId: String,
        displayName: String,
        note: String,
        slug: String,
        recipients: List<String>,
        isChannel: Boolean = false,
        knownTitle: String = "",
    ) {
        val targets = recipients.filter { it.isNotBlank() }.distinct()
        if (targets.isEmpty()) return
        val me = myNodeId() ?: return
        val now = ownRequests.withLock {
            val previous = maxOf(myJoinStore?.get(groupId)?.requestedAtMs ?: 0L,
                joinOutbox?.all()?.firstOrNull { it.groupId == groupId }?.atMs ?: 0L)
            val now = maxOf(clock(), previous + 1)
            // История - лишь для экрана «Мои заявки». Её сбой не должен мешать отправке заявки.
            runCatching {
                myJoinStore?.upsert(
                    MyJoinRequestStore.Entry(
                        groupId = groupId,
                        title = knownTitle,
                        isChannel = isChannel,
                        note = note,
                        requestedAtMs = now,
                        recipients = targets,
                    )
                )
            }.onFailure { Log.w(TAG, "join history save failed: ${it.javaClass.simpleName}: ${it.message}") }
            touchMyJoin()
            // Свою копию храним на этом телефоне: видно, что заявка отправлена, и что с ней решили.
            // ВАЖНО: group_join_requests имеет FK на groups. Для чужой записи из
            // сетевого каталога строки groups ещё нет, поэтому её нельзя писать в
            // эту таблицу — именно это раньше роняло APU при «Вступить»/«Подписаться».
            if (joinRequestStorage(groupDao.getGroupById(groupId) != null) == JoinRequestStorage.LOCAL_GROUP_REQUESTS) {
                groupDao.insertJoinRequest(
                    GroupJoinRequestEntity(
                        groupId = groupId,
                        nodeId = me,
                        displayName = displayName,
                        note = note,
                        requestedAtMs = now,
                        status = "SENT",
                    )
                )
            } else {
                Log.i(TAG, "join request kept in history/outbox: group is not local yet, group=$groupId")
            }
            joinOutbox?.put(GroupJoinOutbox.Entry(groupId, displayName, note, slug, targets, now, 0L, 0))
            now
        }
        val envelope = GroupWire.buildJoinRequest(
            groupId = groupId, displayName = displayName, note = note, slug = slug, requestedAtMs = now,
        )
        runCatching { deliver(groupId, envelope, targets) }
        joinOutbox?.markTried(groupId, clock())
    }

    /** Меняется при каждой правке истории заявок: экран «Мои заявки» перечитывает её. */
    private val myJoinVersion = MutableStateFlow(0L)

    fun touchMyJoin() {
        myJoinVersion.value = myJoinVersion.value + 1
    }

    suspend fun handleForeignDecision(packet: GroupWire.Packet.JoinDecision, senderId: String) {
        val me = myNodeId() ?: return
        val group = groupDao.getGroupById(packet.groupId) ?: return
        val local = groupDao.getMember(packet.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
        // The PENDING -> terminal transition deduplicates even across restarts.
        groupDao.resolveJoin(packet.groupId, senderId, packet.nodeId, packet.requestedAtMs,
            packet.approved, clock(), localDecision = false) ?: return
        broadcastJoinDecision(packet.groupId, packet.nodeId, packet.approved, packet.requestedAtMs, setOf(me, senderId))
    }

    private suspend fun broadcastJoinDecision(groupId: String, nodeId: String, approved: Boolean,
                                              stamp: Long, exclude: Set<String>) {
        val group = groupDao.getGroupById(groupId) ?: return
        if (group.isLeft) return
        val me = myNodeId() ?: return
        val local = groupDao.getMember(groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
        val members = groupDao.getMembers(groupId)
            .filter {
                it.nodeId !in exclude && it.nodeId != nodeId && GroupAuthority.isActiveParticipant(
                    group.ownerId, it.nodeId, it.role, it.isBanned,
                )
            }
            .map { it.nodeId }
            .take(MAX_JOIN_DECISION_RELAY)
        val targets = (listOf(nodeId) + members).filter { it.isNotBlank() && it !in exclude }.distinct()
        if (targets.isEmpty()) return
        runCatching { deliver(groupId, GroupWire.buildJoinDecision(groupId, nodeId, approved, stamp), targets) }
    }

    /** Снять свою заявку: очередь перестаёт её досылать, история и запись в базе удаляются. */
    suspend fun cancelMyJoinRequest(groupId: String) = ownRequests.withLock {
        val me = myNodeId() ?: return
        joinOutbox?.remove(groupId)
        myJoinStore?.remove(groupId)
        groupDao.deleteJoinRequest(groupId, me)
        touchMyJoin()
    }

    /** Отправить заявку снова прямо сейчас (не дожидаясь помпы). false - заявки в очереди нет. */
    suspend fun resendMyJoinRequest(groupId: String): Boolean {
        val outbox = joinOutbox ?: return false
        val entry = outbox.all().firstOrNull { it.groupId == groupId } ?: return false
        val now = clock()
        val envelope = GroupWire.buildJoinRequest(
            groupId = entry.groupId,
            displayName = entry.displayName,
            note = entry.note,
            slug = entry.slug,
            requestedAtMs = entry.atMs,
        )
        runCatching { deliver(entry.groupId, envelope, entry.recipients) }
        outbox.markTried(entry.groupId, now)
        touchMyJoin()
        return true
    }

    /** Мои заявки, новые сверху. Перечитываются при каждом изменении истории. */
    fun observeMyJoinRequests(): Flow<List<MyJoinRequestSummary>> =
        myJoinVersion.map { withContext(Dispatchers.IO) { loadMyJoinRequests() } }

    private fun loadMyJoinRequests(): List<MyJoinRequestSummary> {
        val store = myJoinStore ?: return emptyList()
        val queued = joinOutbox?.all().orEmpty().associateBy { it.groupId }
        return store.all().sortedByDescending { it.requestedAtMs }.map { e ->
            val entry = queued[e.groupId]
            MyJoinRequestSummary(
                groupId = e.groupId,
                title = e.title,
                isChannel = e.isChannel,
                memberCount = e.memberCount,
                ownerName = e.ownerName,
                groupCreatedAtMs = e.groupCreatedAtMs,
                note = e.note,
                requestedAtMs = e.requestedAtMs,
                status = e.status,
                decidedAtMs = e.decidedAtMs,
                ownerReceivedAtMs = e.ownerReceivedAtMs,
                queued = entry != null,
                queueAttempts = entry?.attempts ?: 0,
                lastTryMs = entry?.lastTryMs ?: 0L,
                expiresAtMs = if (entry != null) entry.atMs + JOIN_TTL_MS else 0L,
            )
        }
    }

    suspend fun cancelPendingOnLeave(id: String) = ownRequests.withLock {
        joinOutbox?.remove(id)
        if (myJoinStore?.get(id)?.status == MyJoinRequestStore.PENDING) {
            myJoinStore.remove(id)
            touchMyJoin()
        }
    }

    suspend fun pumpJoinRequests() {
        val outbox = joinOutbox ?: return
        val now = clock()
        val me = myNodeId() ?: return
        // A card can create a local member before the decision arrives. Never
        // use membership as an ACK. History is optional; the queue is durable.
        val due = outbox.due(now, JOIN_RETRY_MS, JOIN_TTL_MS)
        val queued = outbox.all().associateBy { it.groupId }
        val queries = queued.mapValues { it.value.atMs to it.value.recipients }.toMutableMap()
        myJoinStore?.all()?.filter {
            it.status == MyJoinRequestStore.PENDING && now - it.requestedAtMs <= JOIN_TTL_MS
        }?.forEach { queries.putIfAbsent(it.groupId, it.requestedAtMs to it.recipients) }
        for ((id, request) in queries) {
            val targets = request.second.filter { it.isNotBlank() && it != me }.distinct()
            val query = GroupWire.buildJoinStatusQuery(id, me, request.first)
            if (targets.isNotEmpty()) runCatching { deliver(id, query, targets) }
        }
        for (entry in due) {
            if (outbox.all().none { it.groupId == entry.groupId && it.atMs == entry.atMs }) continue
            val envelope = GroupWire.buildJoinRequest(
                groupId = entry.groupId,
                displayName = entry.displayName,
                note = entry.note,
                slug = entry.slug,
                requestedAtMs = entry.atMs,
            )
            runCatching { deliver(entry.groupId, envelope, entry.recipients) }
            outbox.markTried(entry.groupId, now)
        }
    }

    // ── Заявки на вступление ──────────────────────────────────────────────────

    fun observeJoinRequests(groupId: String): Flow<List<JoinRequestSummary>> =
        groupDao.observePendingRequests(groupId).map { list ->
            list.map { JoinRequestSummary(it.groupId, it.nodeId, it.displayName, it.note, it.requestedAtMs) }
        }.flowOn(Dispatchers.IO)

    /** Шаг 1 для частного вступления: заявка уходит администраторам группы. */
    suspend fun sendJoinRequest(groupId: String, note: String): Result<Unit> {
        val me = myNodeId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val admins = groupDao.getAdmins(groupId)
        if (admins.isEmpty()) return Result.failure(IllegalStateException("В группе нет администраторов"))
        sendJoinRequestDurable(
            groupId = groupId,
            displayName = myName(),
            note = note.trim().take(noteLimit),
            slug = groupDao.getGroupById(groupId)?.inviteSlug.orEmpty(),
            recipients = admins.map { it.nodeId }.filter { it != me },
            isChannel = groupDao.getGroupById(groupId)?.isChannel == true,
            knownTitle = groupDao.getGroupById(groupId)?.title.orEmpty(),
        )
        return Result.success(Unit)
    }

    suspend fun decideJoinRequest(
        groupId: String,
        nodeId: String,
        approve: Boolean,
        stamp: Long,
    ): Result<Unit> {
        val me = myNodeId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId) ?: return Result.failure(IllegalStateException("Группа не найдена"))
        groupDao.resolveJoin(groupId, me, nodeId, stamp, approve, clock(), localDecision = true)
            ?: return Result.failure(IllegalStateException("Заявка или права изменились. Обновите список"))
        if (approve) {
            admit(group, nodeId, stamp)
            broadcastJoinDecision(groupId, nodeId, true, stamp, setOf(me))
            // р250: новичок не знает медленного режима - конверт об изменении
            // он пропустил (его здесь не было). Говорим сразу, иначе режим
            // для него начался бы только со следующей правки настройки.
            if (group.slowModeSeconds > 0) {
                backgroundScope.launch {
                    runCatching {
                        deliver(
                            groupId,
                            GroupWire.buildSlowMode(groupId, group.slowModeSeconds),
                            listOf(nodeId),
                        )
                    }.onFailure { Log.w(TAG, "slow mode for newcomer failed: ${it.message}") }
                }
            }
            // Настройки кнопки SOS новичок тоже пропустил: говорим сразу,
            // если они отличаются от принятых по умолчанию, иначе его
            // телефон показал бы кнопку не так, как видит вся группа.
            if (!group.sosEnabled || GroupSos.clampCount(group.sosMessageCount) != GroupSos.DEFAULT_COUNT ||
                GroupSos.normalizePressRole(group.sosPressRole) != GroupSos.PRESS_ALL
            ) {
                backgroundScope.launch {
                    runCatching {
                        deliver(
                            groupId,
                            GroupWire.buildSosSettings(
                                groupId, group.sosEnabled,
                                GroupSos.clampCount(group.sosMessageCount),
                                GroupSos.normalizePressRole(group.sosPressRole),
                            ),
                            listOf(nodeId),
                        )
                    }.onFailure { Log.w(TAG, "sos settings for newcomer failed: ${it.message}") }
                }
            }
            // Свой текст тревоги новичок тоже не слышал: говорим, если задан.
            if (group.sosText.isNotBlank()) {
                backgroundScope.launch {
                    runCatching {
                        deliver(
                            groupId,
                            GroupWire.buildSosText(groupId, group.sosText),
                            listOf(nodeId),
                        )
                    }.onFailure { Log.w(TAG, "sos text for newcomer failed: ${it.message}") }
                }
            }
        } else {
            broadcastJoinDecision(groupId, nodeId, false, stamp, setOf(me))
        }
        return Result.success(Unit)
    }

    /**
     * Карточка группы пришла адресату заявки раньше, чем он вступил: имя,
     * размер, владелец и дата создания - чтобы «Мои заявки» выглядели
     * осмысленно ещё до решения. Принимаем только от тех, кому сами писали.
     */
    suspend fun handleJoinInfo(senderId: String, packet: GroupWire.Packet.JoinInfo) {
        val me = myNodeId() ?: return
        if (packet.requesterId != me) return
        val store = myJoinStore ?: return
        val known = store.get(packet.groupId) ?: return
        if (senderId !in known.recipients) return
        store.update(packet.groupId) {
            it.copy(
                title = packet.title,
                isChannel = packet.isChannel,
                memberCount = packet.memberCount,
                ownerName = packet.ownerName,
                groupCreatedAtMs = packet.createdAtMs,
                ownerReceivedAtMs = if (it.ownerReceivedAtMs > 0L) it.ownerReceivedAtMs else clock(),
            )
        }
        touchMyJoin()
    }

    /** Очередь перестаёт досылать заявку, а история помечает решение владельца. */
    suspend fun acceptMyDecision(packet: GroupWire.Packet.JoinDecision, senderId: String): Boolean = ownRequests.withLock {
        val id = packet.groupId
        val me = myNodeId() ?: return false
        if (packet.nodeId != me) return false
        val known = myJoinStore?.get(id)
        val queued = joinOutbox?.all()?.firstOrNull { it.groupId == id }
        val stamp = queued?.atMs ?: known?.requestedAtMs ?: return false
        if (stamp <= 0 || stamp != packet.requestedAtMs || senderId !in (queued?.recipients ?: known?.recipients.orEmpty())) return false
        if (known?.requestedAtMs == stamp && known.status != MyJoinRequestStore.PENDING) return false
        if (!groupDao.applyOwnJoin(id, me, senderId, stamp, packet.approved, clock(), myName())) return false
        myJoinStore?.update(id) { entry ->
            if (entry.requestedAtMs != stamp) entry else entry.copy(
                status = if (packet.approved) MyJoinRequestStore.APPROVED else MyJoinRequestStore.REJECTED,
                decidedAtMs = clock(),
            )
        }
        joinOutbox?.remove(id)
        touchMyJoin()
        true
    }

    private companion object {
        private const val TAG = "GroupJoinRequests"

        /** Заявки на вступление: повтор раз в 10 минут, хранение до 7 дней. */
        private const val JOIN_RETRY_MS = 10L * 60 * 1000
        private const val JOIN_TTL_MS = 7L * 24 * 60 * 60 * 1000

        /** Сколько участников получают ретрансляцию решения по заявке с одного телефона. */
        private const val MAX_JOIN_DECISION_RELAY = 3
    }
}
