package com.vladimir.messenger.data.repository

import com.vladimir.messenger.data.diagnostics.OperationalDiagnostics
import com.vladimir.messenger.data.diagnostics.OperationalCounter

import android.util.Log
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.dao.MessageReactionDao
import com.vladimir.messenger.util.InlineImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vladimir.messenger.data.chatclear.ChatClearRegistry
import com.vladimir.messenger.data.chatclear.ChatClearWire
import com.vladimir.messenger.data.mirror.MirrorHub
import com.vladimir.messenger.data.schedule.DeferredInboxStore
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Удаление своих сообщений (раунд 135).
 *
 * Просьба владельца: «чтобы можно было удалить своё сообщение у себя, и
 * выбор - удалить у всех». Два действия:
 *  - «у себя» - строка стирается локально, у собеседника остаётся;
 *  - «у всех» - собеседнику уходит короткий конверт `APUDEL1` с идентификатором
 *    сообщения (так же, как у реакций: разбирается ДО сохранения в чат), и
 *    телефон получателя стирает у себя РОВНО сообщение этого отправителя
 *    (`deleteByIdChatAndSender`) - подделать чужое удаление нельзя.
 *
 * Здесь - путь ЛИЧНЫХ чатов; группы и комментарии каналов удаляются тем же
 * способом через GroupRepository (пакет `msdel`), потому что у них свой
 * провод. Превью списка чатов пересчитывается за оставшимся последним
 * сообщением - иначе в списке болтался бы стёртый текст.
 */
@Singleton
class MessageDeletionRepository @Inject constructor(
    private val messageDao: MessageDao,
    private val chatDao: ChatDao,
    private val reactionDao: MessageReactionDao,
    private val outbox: DeletionOutbox,
    private val chatClear: com.vladimir.messenger.data.chatclear.ChatClearDelivery,
    private val groupDao: GroupDao,
    /** р252: удалённое сообщение уносит и карточку своего опроса. */
    private val directPollRepository: com.vladimir.messenger.data.directpoll.DirectPollRepository,
    /** Только для надгробий одиночного удаления (см. [rememberDeleted]). */
    @dagger.hilt.android.qualifiers.ApplicationContext
    private val appContext: android.content.Context,
) {

    /** Удалить сообщение только у себя (в любом чате). */
    suspend fun deleteForMe(chatId: String, messageId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val message = messageDao.getMessageById(messageId)
                ?: return@withContext Result.failure(IllegalStateException("Сообщение не найдено"))
            if (message.chatId != chatId) {
                return@withContext Result.failure(IllegalArgumentException("Сообщение из другого чата"))
            }
            deleteLocal(chatId, messageId)
            // р249: строка стёрта здесь - пусть исчезнет и на втором устройстве
            // личности. Собеседнику такое удаление не уходит: это личное дело
            // владельца переписки.
            publishDeleteForMe(chatId, messageId)
            Result.success(Unit)
        }

    /**
     * р249: рассказать партнёрскому устройству об удалении «у меня».
     *
     * Идентификаторы чатов на устройствах СВОИ, поэтому в кадр уходят не они,
     * а устойчивые ключи переписки: узел собеседника (личный чат) или
     * идентификатор группы/канала (он один на всех устройствах).
     */
    private suspend fun publishDeleteForMe(chatId: String, messageId: String) {
        if (chatId.isBlank() || messageId.isBlank()) return
        if (MirrorHub.isApplyingFrame()) return
        val (peerId, groupId) = conversationKeys(chatId)
        if (peerId.isBlank() && groupId.isBlank()) return
        MirrorHub.publishDeleteForMe(peerId, groupId, messageId)
    }

    /** Устойчивые ключи переписки: узел собеседника и (или) идентификатор группы. */
    private suspend fun conversationKeys(chatId: String): Pair<String, String> {
        if (runCatching { groupDao.getGroupById(chatId) != null }.getOrDefault(false)) {
            return "" to chatId
        }
        val contact = runCatching { chatDao.getChatById(chatId)?.contactId }.getOrNull().orEmpty()
        return contact to ""
    }

    /**
     * р249: партнёрское устройство удалило сообщение «у меня» - стереть ту же
     * строку и здесь. Идентификатор сообщения на обоих устройствах один и тот
     * же (его задаёт отправитель), а чат находим по устойчивому ключу: узел
     * собеседника или идентификатор группы.
     *
     * @return true - кадр распознан (строка стёрта или её здесь нет).
     */
    suspend fun applyMirrorDeleteForMe(
        peerId: String,
        groupId: String,
        messageId: String,
    ): Boolean = withContext(Dispatchers.IO) {
        if (messageId.isBlank()) return@withContext true
        val chatId = if (groupId.isNotBlank()) {
            groupId
        } else {
            if (peerId.isBlank()) return@withContext false
            chatDao.getChatByContactId(peerId)?.id ?: return@withContext false
        }
        val message = messageDao.getMessageById(messageId) ?: return@withContext false
        // Граница чата обязательна: чужой кадр не должен стирать строки вне
        // переписки, о которой в нём сказано.
        if (message.chatId != chatId) return@withContext false
        deleteLocal(chatId, messageId)
        Log.i(TAG, "mirror delete-for-me applied id=$messageId")
        true
    }

    /**
     * Удалить своё сообщение У ВСЕХ (личный чат): конверт собеседнику и
     * стирание у себя независимо от прочтения. Для недоступного собеседника
     * запрос сохраняется и повторяется; удаление на чужом устройстве — best effort.
     */
    suspend fun deleteForAllDirect(chatId: String, messageId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val message = messageDao.getMessageById(messageId)
                ?: return@withContext Result.failure(IllegalStateException("Сообщение не найдено"))
            if (message.chatId != chatId) {
                return@withContext Result.failure(IllegalArgumentException("Сообщение из другого чата"))
            }
            if (!message.isFromMe) {
                return@withContext Result.failure(SecurityException("Удалять у всех можно только своё сообщение"))
            }
            val peer = chatDao.getChatById(chatId)?.contactId?.takeIf { it.isNotBlank() }
                ?: return@withContext Result.failure(IllegalStateException("Собеседник не найден"))
            // Один и тот же момент постановки идёт и в конверт, и в запись
            // очереди: из него выводится устойчивый идентификатор команды
            // (см. [deletionMessageId]), поэтому досылка обновляет ту же самую
            // запись ядра, а не заводит вторую.
            val atMs = System.currentTimeMillis()
            val envelope = "$PREFIX|$chatId|$messageId|$atMs"
            // Раунд 137: команда уходит сразу и хранится в очереди до тех пор,
            // пока собеседник её не подтвердит (ack) - если его нет в сети,
            // помпа досылает, как только он появится. Прочтение не мешает:
            // у себя стираем сразу; удаление у собеседника зависит от доставки запроса.
            // р228: у устройства-зеркала своей сессии нет - конверт несёт
            // активное; подтверждение собеседника вернётся тем же зеркалом
            // (оно придёт как служебный конверт и снимет запись из очереди).
            val viaMirror = MirrorHub.deliverAction(peerId = peer, groupId = "", chatId = chatId, text = envelope)
            val messageIdForWire = deletionMessageId(peer, messageId, atMs)
            val sent = viaMirror || RustBridge.sendMessage(messageIdForWire, chatId, peer, envelope)
            // р229: удаление, сделанное здесь, применяем и на партнёрском
            // устройстве личности (у собеседника строка остаётся).
            if (!viaMirror) {
                MirrorHub.publishOwnAction(peerId = peer, groupId = "", chatId = chatId, text = envelope)
            }
            outbox.add(
                DeletionOutbox.Entry(
                    targetId = messageId,
                    kind = DeletionOutbox.KIND_DIRECT,
                    chatId = chatId,
                    peerId = peer,
                    deleterId = "",
                    atMs = atMs,
                    // `sent=false` значит «прямой ноги не было» (запись уже
                    // в очереди ядра), поэтому первая помпа подстрахует её
                    // сразу, а не через десять минут.
                    lastTryMs = if (sent) atMs else 0L,
                    attempts = if (sent) 1 else 0,
                    tried = emptyList(),
                ),
            )
            OperationalDiagnostics.tracker.count(OperationalCounter.DELETE_REQUESTED)
            deleteLocal(chatId, messageId)
            Result.success(Unit)
        }

    /**
     * р228: удаление сделано на ПАРТНЁРСКОМ устройстве - активный стирает то
     * же сообщение у себя. Подтверждение не шлём (его отправит вызывающий),
     * поэтому это не [routeIncoming].
     */
    suspend fun applyMirrorOutgoing(peerId: String, text: String): Boolean {
        if (chatClear.applyMirrorOutgoing(peerId, text)) return true
        if (!text.startsWith("$PREFIX|")) return false
        val parts = text.split('|')
        if (parts.size != 4) return true
        val targetId = parts[2]
        if (peerId.isBlank() || targetId.isBlank()) return true
        withContext(Dispatchers.IO) {
            val chat = chatDao.getChatByContactId(peerId) ?: return@withContext
            // р249: удаление сделано САМИМ владельцем на втором устройстве,
            // поэтому стирается его собственное сообщение, а не строка
            // собеседника: фильтр по отправителю (peerId) здесь ошибочен и
            // не находил ничего - после такого удаления строка оставалась на
            // активном устройстве, хотя собеседнику уже ушло «удали у всех».
            val removed = messageDao.deleteByIdAndChat(targetId, chat.id)
            if (removed > 0) {
                reactionDao.deleteForMessage(targetId)
                refreshPreview(chat.id)
                Log.i(TAG, "mirror delete applied id=$targetId (партнёрское устройство)")
            }
        }
        return true
    }

    /**
     * Входящий конверт «удали у всех» в личном чате. Возвращает true, если
     * это конверт удаления (разобран или испорчен) - службу не сохранять
     * его как текст.
     */
    suspend fun routeMirrorIncoming(senderId: String, text: String, authenticated: Boolean = false): Boolean =
        chatClear.routeMirrorIncoming(senderId, text, authenticated) ||
            routeIncoming(senderId, text, authenticated)

    suspend fun routeIncoming(senderId: String, text: String, authenticated: Boolean = false): Boolean {
        if (chatClear.routeIncoming(senderId, text, authenticated)) return true
        if (!text.startsWith("$PREFIX|")) return false
        if (!authenticated) {
            Log.w(TAG, "unauthenticated delete control from ${senderId.takeLast(8)} dropped")
            return true
        }
        val parts = text.split('|')
        // Раунд 137: подтверждение доставки - отправитель снимает команду
        // с очереди и больше не досылает.
        if (parts.size == 3 && parts[1] == "ack") {
            val ackedId = parts[2]
            if (ackedId.isBlank()) return true
            withContext(Dispatchers.IO) {
                // Peer/target scoping prevents removing another conversation's
                // request, but the legacy ingress still needs authentication.
                if (outbox.acknowledgeDirect(senderId, ackedId)) {
                    OperationalDiagnostics.tracker.count(OperationalCounter.DELETE_ACK_MATCHED)
                }
            }
            return true
        }
        if (parts.size != 4) {
            Log.w(TAG, "delete envelope from ${senderId.takeLast(8)} is malformed, dropped")
            return true
        }
        val targetId = parts[2]
        if (senderId.isBlank() || targetId.isBlank()) return true
        withContext(Dispatchers.IO) {
            // chatId в конверте - локальный чат ОТПРАВИТЕЛЯ (как у реакций):
            // свой чат находим по отправителю, а не по содержимому пакета.
            val chat = chatDao.getChatByContactId(senderId) ?: return@withContext
            val removed = messageDao.deleteByIdChatAndSender(targetId, chat.id, senderId)
            if (removed > 0) {
                reactionDao.deleteForMessage(targetId)
                refreshPreview(chat.id)
                Log.i(TAG, "remote delete applied id=$targetId from=${senderId.takeLast(8)}")
            }
            // Подтверждаем: отправитель перестанет досылать это удаление.
            runCatching {
                // Тот же приём, что и у самой команды: подтверждение выводится
                // из (отправитель, сообщение), поэтому повторный ack на
                // повторно пришедшую команду не заводит в ядре вторую запись.
                RustBridge.sendMessage(
                    deletionAckId(senderId, targetId), chat.id, senderId,
                    "$PREFIX|ack|$targetId",
                )
            }
        }
        return true
    }

    /**
     * Раунд 137: досылка сохранённых команд «удалить у всех». Вызывается из
     * периодической помпы сервиса; одна попытка на запись раз в
     * [RETRY_INTERVAL_MS], записи старше [TTL_MS] сгорают. Запись direct
     * живёт до ack собеседника.
     */
    suspend fun pump() {
        try { chatClear.pump() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { Log.w(TAG, "Chat clear retry failed", error) }
        val now = System.currentTimeMillis()
        val due = outbox.due(now, RETRY_INTERVAL_MS, TTL_MS)
            .filter { it.kind == DeletionOutbox.KIND_DIRECT }
        for (entry in due) {
            val chat = chatDao.getChatByContactId(entry.peerId)
            if (chat == null) {
                // Чат удалён - команде здесь больше некуда идти.
                outbox.remove(entry.kind, entry.chatId, entry.targetId)
                continue
            }
            val envelope = "$PREFIX|${chat.id}|${entry.targetId}|${entry.atMs}"
            val sent = runCatching {
                if (MirrorHub.deliverAction(entry.peerId, "", chat.id, envelope)) {
                    true
                } else {
                    // Тот же идентификатор, что у первой попытки: ядро
                    // ОБНОВЛЯЕТ свою запись (`retryMessage`), а не заводит
                    // вторую. `sendMessage` остаётся запасным путём на случай,
                    // когда первой попытки в ядре не было вовсе.
                    val wireId = deletionMessageId(entry.peerId, entry.targetId, entry.atMs)
                    RustBridge.retryMessage(wireId, chat.id, entry.peerId, envelope) ||
                        RustBridge.sendMessage(wireId, chat.id, entry.peerId, envelope)
                }
            }.getOrDefault(false)
            // Счётчик считает ПОПЫТКИ досылки, а не доставки. `sent` здесь -
            // результат ПРЯМОЙ ноги (`send_message_inner` возвращает
            // `direct_send_ok`), поэтому ложь бывает в обоих направлениях:
            // и «не отправлено вовсе», и «отдано в очередь брокера» дают
            // `false`. Правка того же дня, считавшая только `sent`, дала бы
            // `delete_retry=0` у собеседника без прямого канала - то есть
            // ровно ту же неправду, только наоборот (2026-10-15). Правду о
            // досылке даёт пара счётчиков: попытки здесь, подтверждения -
            // `DELETE_ACK_MATCHED`.
            OperationalDiagnostics.tracker.count(OperationalCounter.DELETE_RETRY)
            // Отметка попытки держит интервал [RETRY_INTERVAL_MS]: иначе помпа
            // дёргала бы одну и ту же запись без паузы.
            outbox.markTried(entry, now)
            // Пишем каждую попытку с признаком прямой ноги: по строке видно и
            // работу помпы, и то, что собеседник не подтверждает.
            Log.i(TAG, "delete retry id=${entry.targetId} to ${entry.peerId.takeLast(8)} direct=$sent (attempt ${entry.attempts + 1})")
        }
    }

    /**
     * Устойчивый идентификатор команды удаления (2026-10-15).
     *
     * Раньше каждая досылка уходила со случайным UUID: для ядра это
     * НОВОЕ сообщение, поэтому своя очередь пересылки росла с каждым повтором
     * (в отчёте второго телефона: `своих=1000`, вытеснено своих 5347), а
     * собеседник получал одну и ту же команду многократно. Идентификатор
     * выводится из (собеседник, сообщение, момент постановки) и потому
     * совпадает у первой отправки и у каждой досылки - тот же приём, что у
     * [com.vladimir.messenger.data.security.EphemeralControl.transportId] для
     * служебных сигналов.
     */
    private fun deletionMessageId(peerId: String, targetId: String, atMs: Long): String =
        UUID.nameUUIDFromBytes("apu-delete:$peerId:$targetId:$atMs".toByteArray(Charsets.UTF_8)).toString()

    /** Устойчивый идентификатор подтверждения «удали у всех» (см. выше). */
    private fun deletionAckId(peerId: String, targetId: String): String =
        UUID.nameUUIDFromBytes("apu-delack:$peerId:$targetId".toByteArray(Charsets.UTF_8)).toString()

    /** Стереть сообщение и его реакции, пересчитать превью чата. */
    private suspend fun deleteLocal(chatId: String, messageId: String) {
        // Куски длинного текста (InlineImage-хвосты) - долой вместе с головой:
        // иначе после удаления головы в ленте оставался бы обрывок.
        val stale = messageDao.getByContentPattern(chatId, InlineImage.textPartPattern(messageId))
            .filter { InlineImage.parseTextPart(it.content)?.headId == messageId }
        // До удаления, а не после: поздняя копия того же письма, пришедшая
        // из почтового ящика, обязана встретить надгробие, иначе удалённое
        // «у себя» сообщение вернулось бы в ленту. Регистрируем ровно те
        // строки, которые сейчас стираем.
        rememberDeleted(chatId, messageId, stale.map { it.id })
        for (row in stale) messageDao.deleteById(row.id)
        messageDao.deleteById(messageId)
        reactionDao.deleteForMessage(messageId)
        // р252: карточка опроса без своего сообщения-вопроса - сирота.
        runCatching { directPollRepository.deleteForMessage(messageId) }
        refreshPreview(chatId)
    }

    /**
     * Надгробия для путей, которые принимают чужие копии уже удалённого
     * сообщения (почтовый ящик push, повторная сборка при обмене файлами).
     *
     * Тихо пропускаем, если собеседник неизвестен или надгробий больше
     * допустимого батча: это защита от ВОЗВРАТА, а не обязательство удаления,
     * поэтому сама команда удаления не должна из-за неё сорваться. Для группы
     * маршрут почтового ящика не используется вовсе.
     */
    private suspend fun rememberDeleted(chatId: String, messageId: String, tailIds: List<String>) {
        val peer = runCatching { chatDao.getChatById(chatId)?.contactId }.getOrNull().orEmpty()
        if (peer.isBlank() || messageId.isBlank()) return
        val ids = (listOf(messageId) + tailIds).distinct()
        if (ids.size > ChatClearWire.MAX_IDS) return
        try {
            val owner = DeferredInboxStore.owner(appContext)
            ChatClearRegistry.store(appContext).remember(owner = owner, peer = peer, ids = ids)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Не логируем ни собеседника, ни идентификатор.
            Log.w(TAG, "delete tombstone not stored")
        }
    }

    /** Превью списка чатов - за оставшимся последним сообщением. */
    private suspend fun refreshPreview(chatId: String) {
        val last = messageDao.getLatest(chatId)
        if (last == null) {
            chatDao.updateLastMessage(chatId, "", 0L)
            return
        }
        chatDao.updateLastMessage(chatId, previewOf(last.content), last.timestamp)
    }

    /** Те же правила, что у GroupRepository.preview: без служебных строк. */
    private fun previewOf(content: String): String {
        if (com.vladimir.messenger.data.gif.GifLibrary.isGifRef(content)) {
            return "\ud83d\uddbc Гифка"
        }
        val clean = InlineImage.stripImage(content)
        val shown = if (clean.isBlank() && (InlineImage.hasImage(content) || InlineImage.photoCount(content) > 0)) {
            "Фото"
        } else {
            clean
        }
        return shown.replace('\n', ' ').take(PREVIEW_CHARS)
    }

    companion object {
        private const val TAG = "MsgDeletion"

        /** Маркер конверта «удали у всех» в личном чате. */
        const val PREFIX = "APUDEL1"

        /** Повторная досылка сохранённой команды - не чаще раза в столько. */
        const val RETRY_INTERVAL_MS = 10L * 60 * 1000

        /** Сколько хранить недоставленную команду (потом она сгорает). */
        const val TTL_MS = 7L * 24 * 60 * 60 * 1000

        private const val PREVIEW_CHARS = 80
    }
}
