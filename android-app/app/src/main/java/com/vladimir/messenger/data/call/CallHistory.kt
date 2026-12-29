package com.vladimir.messenger.data.call

import android.util.Log
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.entity.ChatEntity
import com.vladimir.messenger.data.local.entity.MessageEntity
import com.vladimir.messenger.domain.model.MessageStatus
import com.vladimir.messenger.util.ChatPreviews
import com.vladimir.messenger.util.NodeIds
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Запись о звонке в личном чате (как в Telegram: кто звонил, когда, сколько
 * длился разговор, пропущенные). Строка хранится локально на каждом телефоне
 * со своим взглядом на звонок: звонящий видит «исходящий», принимающий —
 * «входящий» или «пропущенный». В сеть ничего не отправляется.
 *
 * Проводной формат содержимого сообщения: `APUCALLLOG1|<kind>|<секунды>|<видео>`.
 * Префикс не пересекается с `APUCALL1|` (служебная сигнализация): общий страж
 * [ChatPreviews.isServicePacket] такую строку сообщением не отсекает.
 */
object CallLogMarker {

    const val PREFIX = "APUCALLLOG1|"

    enum class Kind(val wire: String) {
        OUT("out"),
        IN("in"),
        MISSED("missed"),
        DECLINED("declined"),
        FAILED("failed"),
        ;

        companion object {
            fun fromWire(wire: String): Kind? = entries.firstOrNull { it.wire == wire }
        }
    }

    data class Entry(
        val kind: Kind,
        /** Длительность разговора в секундах; 0 — разговора не было. */
        val durationSec: Long,
        val video: Boolean,
    ) {
        /** Человеческая подпись для списков чатов и уведомлений (без контекста). */
        fun previewLabel(): String {
            val title = when (kind) {
                Kind.OUT -> "📞 Исходящий звонок"
                Kind.IN -> "📞 Входящий звонок"
                Kind.MISSED -> "📵 Пропущенный звонок"
                Kind.DECLINED -> "📞 Входящий звонок отклонён"
                Kind.FAILED -> "📞 Звонок не состоялся"
            }
            return if (durationSec > 0L) title + " · " + formatDuration(durationSec) else title
        }
    }

    fun build(kind: Kind, durationSec: Long, video: Boolean): String =
        PREFIX + kind.wire + "|" + durationSec.coerceAtLeast(0L) + "|" + if (video) "1" else "0"

    fun parse(raw: String?): Entry? {
        if (raw == null) return null
        val t = raw.trim()
        if (!t.startsWith(PREFIX)) return null
        val parts = t.substring(PREFIX.length).split("|")
        if (parts.size != 3) return null
        val kind = Kind.fromWire(parts[0]) ?: return null
        val durationSec = parts[1].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val video = when (parts[2]) {
            "0" -> false
            "1" -> true
            else -> return null
        }
        return Entry(kind, durationSec, video)
    }

    /** «2:15» / «1:02:15» — как таймер на экране звонка. */
    fun formatDuration(durationSec: Long): String {
        val sec = durationSec.coerceAtLeast(0L)
        val hours = sec / 3600
        val minutes = (sec % 3600) / 60
        val seconds = sec % 60
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

}

/**
 * Классификация исхода по наблюдению за звонком. Тексты концов — те же
 * русские слова, что ставит `CallManager.endTextFor` («Отклонено» — нажал
 * красную трубку принимающий, «Не удалось соединить» — медиа не поднялось).
 */
internal fun classifyCallLog(
    outgoing: Boolean,
    sawActive: Boolean,
    endText: String,
): CallLogMarker.Kind = when {
    sawActive -> if (outgoing) CallLogMarker.Kind.OUT else CallLogMarker.Kind.IN
    outgoing -> CallLogMarker.Kind.OUT
    endText == "Отклонено" -> CallLogMarker.Kind.DECLINED
    endText == "Не удалось соединить" -> CallLogMarker.Kind.FAILED
    else -> CallLogMarker.Kind.MISSED
}

/**
 * Наблюдатель за [CallManager.uiState]: на переходе в ENDED записывает одну
 * строку о звонке в личный чат собеседника. `CallManager` не трогаем (файл у
 * потолка), картинку звонка читаем только на чтение.
 */
@Singleton
class CallHistoryRecorder @Inject constructor(
    private val callManager: CallManager,
    private val chatDao: ChatDao,
    private val messageDao: MessageDao,
) {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    @Volatile private var started = false

    /** Уже записанные звонки (callId): ENDED может прийти не один раз. */
    private val recordedIds = LinkedHashSet<String>()

    private data class FinishedCall(
        val callId: String,
        val peerId: String,
        val peerName: String,
        val outgoing: Boolean,
        val video: Boolean,
        val startedAtMs: Long,
        val connectedAtMs: Long,
        val endedAtMs: Long,
        val kind: CallLogMarker.Kind,
    )

    fun start() {
        if (started) return
        started = true
        scope.launch {
            var currentCallId = ""
            var firstSeenMs = 0L
            var sawActive = false
            var connectedAtMs = 0L
            callManager.uiState.collect { state ->
                val callId = state.callId
                if (callId.isBlank()) {
                    currentCallId = ""
                    firstSeenMs = 0L
                    sawActive = false
                    connectedAtMs = 0L
                    return@collect
                }
                if (callId != currentCallId) {
                    currentCallId = callId
                    firstSeenMs = System.currentTimeMillis()
                    sawActive = false
                    connectedAtMs = 0L
                }
                if (state.phase == CallStateMachine.Phase.ACTIVE) sawActive = true
                if (state.connectedAtMs > 0L) connectedAtMs = state.connectedAtMs
                if (state.phase == CallStateMachine.Phase.ENDED && callId !in recordedIds) {
                    recordedIds.add(callId)
                    while (recordedIds.size > 256) {
                        val eldest = recordedIds.iterator()
                        if (eldest.hasNext()) {
                            eldest.next()
                            eldest.remove()
                        } else {
                            break
                        }
                    }
                    val finished = FinishedCall(
                        callId = callId,
                        peerId = state.peerId,
                        peerName = state.peerName,
                        outgoing = state.outgoing,
                        video = state.video,
                        startedAtMs = firstSeenMs,
                        connectedAtMs = connectedAtMs,
                        endedAtMs = System.currentTimeMillis(),
                        kind = classifyCallLog(
                            outgoing = state.outgoing,
                            sawActive = sawActive,
                            endText = state.endText,
                        ),
                    )
                    scope.launch { recordFinishedCall(finished) }
                }
            }
        }
    }

    private suspend fun recordFinishedCall(finished: FinishedCall) {
        // Групповых звонков у CallManager нет, но страж на всякий случай:
        // запись пишется только в личный чат по pk_-идентификатору.
        if (!NodeIds.isNodeId(finished.peerId)) return
        try {
            val peerId = finished.peerId
            val chat = chatDao.getChatByContactId(peerId) ?: ChatEntity(
                id = UUID.randomUUID().toString(),
                contactId = peerId,
                contactName = finished.peerName.ifBlank { peerId.takeLast(8) },
            ).also { chatDao.insertChat(it) }

            val durationSec = if (finished.connectedAtMs > 0L) {
                ((finished.endedAtMs - finished.connectedAtMs) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            }
            val timestamp = finished.startedAtMs.takeIf { it > 0L }
                ?: finished.connectedAtMs.takeIf { it > 0L }
                ?: finished.endedAtMs
            val content = CallLogMarker.build(finished.kind, durationSec, finished.video)
            val inserted = messageDao.insertMessageIgnore(
                MessageEntity(
                    // Детерминированный id: повторная запись того же звонка
                    // упрётся в IGNORE, а не плодит дубли.
                    id = "calllog:" + finished.callId,
                    chatId = chat.id,
                    senderId = if (finished.outgoing) "self" else peerId,
                    content = content,
                    timestamp = timestamp,
                    // READ у входящих: запись в ленте не должна накручивать
                    // непрочитанные (входящий звонок уже прозвонился сам).
                    status = if (finished.outgoing) MessageStatus.SENT.name else MessageStatus.READ.name,
                    isFromMe = finished.outgoing,
                    recipientId = if (finished.outgoing) peerId else "",
                ),
            )
            if (inserted != -1L) {
                val lastTime = chatDao.getChatById(chat.id)?.lastMessageTime ?: 0L
                if (timestamp >= lastTime) {
                    chatDao.updateLastMessage(
                        chat.id,
                        ChatPreviews.human(content) ?: content,
                        timestamp,
                    )
                }
                Log.i(
                    TAG,
                    "call log recorded: kind=${finished.kind.wire} dur=${durationSec}s " +
                        "video=${finished.video} peer=${peerId.takeLast(6)}",
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "call log record failed: ${t.message}")
        }
    }

    private companion object {
        const val TAG = "CallHistory"
    }
}
