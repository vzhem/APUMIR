package com.vladimir.messenger.data.story

import android.content.Context
import android.util.AtomicFile
import com.vladimir.messenger.data.diagnostics.readBoundedDiagnosticText
import com.vladimir.messenger.data.diagnostics.OperationalCounter
import com.vladimir.messenger.data.diagnostics.OperationalDiagnostics
import com.vladimir.messenger.data.diagnostics.TransferDiagnostics
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Bounded phone-owned retry metadata. No HTTP, cleartext fallback or key creation. */
internal object DurableStorySender {
    /**
     * Потолок одного обхода досылки историй.
     *
     * 25 с — как бюджет прохода `PushWakeSync` (PR #173): один круг не должен
     * соперничать с файлами и событиями ядра за общий насос службы.
     */
    private const val MAX_PUMP_MS = 25_000L

    private val lock = Any()
    private val pumpMutex = Mutex()
    private var file: AtomicFile? = null
    private var queue = StoryDeliveryQueue()
    private var status = "not_loaded"

    private fun load(context: Context) {
        if (file != null) return
        file = AtomicFile(File(context.noBackupFilesDir, "story-delivery-v1.json"))
        status = "ready"
        runCatching {
            val target = file!!
            val array = JSONArray(target.openRead().use { input ->
                require(target.baseFile.length() <= 262144)
                readBoundedDiagnosticText(input, 262144)
            })
            require(array.length() <= StoryDeliveryQueue.MAX_ENTRIES)
            queue = StoryDeliveryQueue((0 until array.length()).map { index ->
                val row = array.getJSONObject(index)
                StoryDeliveryEntry(row.getString("story"), row.getString("owner"), row.getString("peer"),
                    row.getLong("created"), row.optBoolean("revoke"), row.optInt("part"), row.optLong("due"),
                    row.optLong("attempts"))
            })
        }.onFailure {
            val target = file!!.baseFile
            if (target.exists() || File(target.path + ".bak").exists()) status = "read_failed"
        }
    }
    private fun save(): Boolean {
        val target = file ?: return false
        var stream: java.io.FileOutputStream? = null
        return try {
            val array = JSONArray()
            queue.snapshot().forEach { row -> array.put(JSONObject().put("story", row.storyId).put("owner", row.owner)
                .put("peer", row.peer).put("created", row.createdAtMs).put("revoke", row.revoke).put("part", row.nextPart).put("due", row.nextAttemptAtMs)
                .put("attempts", row.failedAttempts)) }
            val bytes = array.toString().toByteArray(Charsets.UTF_8)
            check(bytes.size <= 262144)
            stream = target.startWrite(); stream.write(bytes); target.finishWrite(stream)
            status = "ready"; true
        } catch (_: Exception) { stream?.let { target.failWrite(it) }; status = "write_failed"; false }
    }
    fun enqueue(context: Context, story: StoryStore.Story, peers: List<String>, revoke: Boolean = false): Boolean = synchronized(lock) {
        load(context)
        if (status == "read_failed") return@synchronized false // Do not overwrite an unreadable queue silently.
        if (peers.isEmpty()) {
            OperationalDiagnostics.tracker.count(OperationalCounter.STORY_NO_AUDIENCE)
            TransferDiagnostics.recordWarning("story", "нет контактов для рассылки истории")
            return@synchronized false
        }
        queue.purge(System.currentTimeMillis())
        val accepted = queue.enqueue(story.id, story.authorId, peers, story.createdAtMs, revoke)
        val persisted = save()
        OperationalDiagnostics.tracker.count(if (accepted && persisted) OperationalCounter.STORY_ENQUEUED else OperationalCounter.STORY_QUEUE_FULL)
        accepted && persisted
    }

    /**
     * Досылка. [wakePeer] — собеседник, который только что появился в сети:
     * его записи идут вне очереди.
     *
     * Зачем. При живом соседе внешний канал закрыт правилом «рой прежде
     * внешнего», и единственный путь к другу — прямой, пока тот в сети. Пакеты
     * истории ждали своей минуты после неудачи и могли пропустить короткое
     * появление получателя; у сообщений такой толчок есть
     * (`retryPendingMessagesForPeer` по presence), у историй его не было.
     */
    suspend fun pump(
        context: Context,
        ownId: String,
        wakePeer: String? = null,
        send: suspend (String, String, String) -> Boolean,
    ) = pumpMutex.withLock {
        val now = System.currentTimeMillis()
        val due = synchronized(lock) {
            load(context)
            if (status == "read_failed") return@withLock
            val expired = queue.purge(now)
            OperationalDiagnostics.tracker.count(OperationalCounter.STORY_EXPIRED, expired.toLong())
            val woken = if (wakePeer.isNullOrBlank()) 0 else queue.wake(wakePeer, ownId, now)
            if (woken > 0) {
                OperationalDiagnostics.tracker.count(OperationalCounter.STORY_PRESENCE_WAKE, woken.toLong())
            }
            // Появление собеседника возвращает и те записи, что уже упёрлись в
            // потолок прямых попыток: иначе пакет остался бы ждать конца суток,
            // пока получатель в сети.
            val reset = if (wakePeer.isNullOrBlank()) 0 else queue.resetForPresence(wakePeer, ownId, now)
            if (woken > 0 || reset > 0) save()
            queue.due(now, ownId)
        }
        // At most 16 packets per service pump, fair rotation across recipients.
        //
        // Плюс общий бюджет времени на весь обход. Отчёт 2026-12-06 13:47
        // (HONOR, v11.74.585): `op=story_pump · max_ms=111194` — один цикл
        // держал службу 111 с (в отчёте 12:59 было 81 с). Причина не в числе
        // пакетов: их не больше 16, но каждый `send` ждёт ответа сети без
        // своего таймаута, и очередь складывается. Насос службы общий: пока он
        // занят, не идут файлы, события ядра и отложенные письма, а
        // `coreWorkWakeLock` не отпускается. Бюджет ограничивает круг сверху;
        // недоставленные части остаются в очереди на диске и уходят следующим
        // кругом, поэтому потолок ничего не теряет.
        val packetCache = HashMap<String, List<String>>()
        var attempted = 0
        for (entry in due) {
            if (attempted > 0 && System.currentTimeMillis() - now >= MAX_PUMP_MS) break
            attempted++
            if (!synchronized(lock) { queue.contains(entry) }) continue
            // Чёрный список: запись заблокированному не шлём и снимаем её —
            // иначе насос крутил бы её вечно. Разблокировка историю не вернёт:
            // она живёт сутки, к тому моменту ей всё равно конец.
            if (com.vladimir.messenger.data.block.BlocklistStore.isBlocked(entry.peer)) {
                synchronized(lock) { queue.remove(entry); save() }
                continue
            }
            val packets = packetCache.getOrPut(entry.storyId + if (entry.revoke) ":revoke" else ":publish") {
                // Сборка пакетов может отказать (неканонический base64 снимка,
                // пакет больше 16 КиБ). Раньше такое исключение вылетало из
                // всего цикла досылки: одна испорченная запись останавливала
                // рассылку ОСТАЛЬНЫХ историй, и в журнале не было ни слова о
                // причине. Теперь отказ принадлежит одной записи.
                runCatching {
                    if (entry.revoke) listOf(StoryStore.PREFIX + JSONObject().put("id", entry.storyId)
                        .put("kind", StoryRevoke.KIND).put("ts", entry.createdAtMs))
                    else StoryStore.active(now).firstOrNull { it.mine && it.id == entry.storyId && it.authorId == ownId }
                        ?.let { StoryStore.encodePackets(it) }.orEmpty()
                }.getOrElse { error ->
                    TransferDiagnostics.recordWarning(
                        "story",
                        "пакеты истории не собрались (" + (error::class.simpleName ?: "ошибка") + "); запись досылки снята",
                    )
                    emptyList()
                }
            }
            if (packets.isEmpty() || entry.nextPart !in packets.indices) {
                synchronized(lock) { queue.remove(entry); save() }
                TransferDiagnostics.recordWarning("story", "исходная история недоступна для досылки; данные контактов не копируются")
                continue
            }
            val metrics = OperationalDiagnostics.tracker
            metrics.count(OperationalCounter.STORY_PACKET_ATTEMPTS)
            val accepted = try { send(entry.peer, packets[entry.nextPart], StoryOutbox.transportId(if (entry.revoke) "revoke:" + entry.storyId else entry.storyId, entry.nextPart)) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            metrics.count(if (accepted) OperationalCounter.STORY_PACKET_ACCEPTED else OperationalCounter.STORY_PACKET_DEFERRED)
            synchronized(lock) {
                val current = queue.contains(entry)
                queue.result(entry, accepted, packets.size, System.currentTimeMillis())
                if (current && accepted && entry.nextPart + 1 == packets.size) metrics.count(OperationalCounter.STORY_TRANSPORT_ROUND_COMPLETE)
                save()
            }
        }
    }

    fun report(context: Context): String = synchronized(lock) {
        load(context)
        val rows = queue.snapshot()
        val oldest = rows.minOfOrNull { it.createdAtMs }?.let { (System.currentTimeMillis() - it).coerceAtLeast(0) }
        "[доставка историй]\nstory_outbox=$status · pending_recipient_jobs=${rows.size} · max_jobs=256 · oldest_age_ms=${oldest ?: -1}\n" +
            "TTL=24ч; до 16 пакетов за цикл; retry=60с; потолок прямых повторов на часть и получателя, возврат по появлению получателя; очередь переживает рестарт отправителя. Транспортный успех не подтверждает показ/сохранение у друга.\n"
    }
}
