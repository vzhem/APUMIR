package com.vladimir.messenger.data.block

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Чёрный список этого телефона (владелец, 2026-12-28).
 *
 * Заблокированный абонент не может: писать личные сообщения (отсекаются в
 * `ChatRepository.saveIncomingMessage` до записи), звонить (offer гасится в
 * `CallManager.onOfferPacket`), ставить реакции в личных чатах, присылать
 * истории и отклики на мои истории, видеть мои истории (исключён из
 * получателей). Самое важное: блокировка — местная. Она не прячет сообщения
 * человека в группах и каналах: там работает бан администратора группы.
 *
 * Хранилище — маленький файл в SharedPreferences (записей — единицы), доступ
 * с любого потока; состояние раздаётся StateFlow, поэтому профили, чат и
 * настройки перерисовываются сами при блокировке/разблокировке.
 */
data class BlocklistEntry(
    val nodeId: String,
    val displayName: String,
    val blockedAtMs: Long,
)

object BlocklistStore {
    private const val PREFS = "apu_blocklist"
    private const val KEY = "entries_v1"

    private val lock = Any()
    @Volatile private var loaded = false

    private val _entries = MutableStateFlow<List<BlocklistEntry>>(emptyList())

    /** Все заблокированные, свежие сверху. */
    val entries: StateFlow<List<BlocklistEntry>> = _entries.asStateFlow()

    private val _blockedIds = MutableStateFlow<Set<String>>(emptySet())

    /** Только id: горячий путь проверок на приёме сообщений. */
    val blockedIds: StateFlow<Set<String>> = _blockedIds.asStateFlow()

    /** Поднять с диска: вызывается в `MessengerApplication.onCreate`. */
    fun init(context: Context) {
        ensureLoaded(context.applicationContext)
    }

    /**
     * Заблокирован ли узел. Без контекста — по уже загруженному состоянию
     * (отсечения в сторах/менеджерах без доступа к контексту); до загрузки
     * (раньше init) отвечает «нет»: приложение гарантированно инициализируется
     * в `Application.onCreate` раньше службы и экранов.
     */
    fun isBlocked(nodeId: String): Boolean =
        loaded && canonicalBlocklistId(nodeId).let { it.isNotBlank() && it in _blockedIds.value }

    /** То же с контекстом: при необходимости подгружает список с диска. */
    fun isBlocked(context: Context, nodeId: String): Boolean {
        ensureLoaded(context.applicationContext)
        return isBlocked(nodeId)
    }

    /** Запись по узлу или null. */
    fun entry(nodeId: String): BlocklistEntry? =
        _entries.value.firstOrNull { it.nodeId == canonicalBlocklistId(nodeId) }

    /** Заблокировать: имя — снимок на этот момент (контакт могли потом удалить). */
    fun block(context: Context, nodeId: String, displayName: String) {
        val id = canonicalBlocklistId(nodeId)
        if (id.isBlank()) return
        synchronized(lock) {
            ensureLoadedLocked(context.applicationContext)
            if (_entries.value.any { it.nodeId == id }) return
            val next = _entries.value + BlocklistEntry(id, cleanBlocklistName(displayName), System.currentTimeMillis())
            publishLocked(next)
            persistLocked(context.applicationContext)
        }
    }

    /** Снять блокировку. Сообщения, пришедшие пока была блокировка, не вернутся. */
    fun unblock(context: Context, nodeId: String) {
        val id = canonicalBlocklistId(nodeId)
        if (id.isBlank()) return
        synchronized(lock) {
            ensureLoadedLocked(context.applicationContext)
            if (_entries.value.none { it.nodeId == id }) return
            publishLocked(_entries.value.filterNot { it.nodeId == id })
            persistLocked(context.applicationContext)
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) { ensureLoadedLocked(context) }
    }

    private fun ensureLoadedLocked(context: Context) {
        if (loaded) return
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "")
            .orEmpty()
        publishLocked(parseBlocklist(raw))
        loaded = true
    }

    private fun publishLocked(list: List<BlocklistEntry>) {
        val sorted = list.sortedByDescending { it.blockedAtMs }
        _entries.value = sorted
        _blockedIds.value = sorted.map { it.nodeId }.toSet()
    }

    private fun persistLocked(context: Context) {
        // commit(), а не apply(): блокировка — редкое действие человека,
        // и потерянная запись из-за убийства процесса хуже короткой записи.
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, serializeBlocklist(_entries.value))
            .commit()
    }
}

/**
 * Каноническая форма id для списка: тот же вид, что у рангов/презенса
 * (нижний регистр валидного pk_), иначе — обрезанная строка как есть.
 * Запись и проверка проходят через одну функцию, поэтому совпадают всегда.
 */
internal fun canonicalBlocklistId(nodeId: String): String =
    com.vladimir.messenger.data.rank.RankWire.canonicalNodeId(nodeId) ?: nodeId.trim()


/**
 * Имя в запись: разделители формата (| и перевод строки) не должны ломать
 * строку файла. Имена с такими символами превратятся в пробелы — это снимок
 * для списка, а не источник истины.
 */
internal fun cleanBlocklistName(name: String): String =
    name.replace('|', ' ').replace('\n', ' ').replace('\r', ' ').trim()

/** Строка файла: `nodeId|blockedAtMs|имя` на запись, перевод строки между ними. */
internal fun serializeBlocklist(entries: List<BlocklistEntry>): String =
    entries.joinToString("\n") { "${it.nodeId}|${it.blockedAtMs}|${it.displayName}" }

/** Разбор строки файла; битые строки пропускаются, дубли гасятся первой встречной. */
internal fun parseBlocklist(raw: String): List<BlocklistEntry> {
    if (raw.isBlank()) return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<BlocklistEntry>()
    for (line in raw.lineSequence()) {
        val parts = line.split('|', limit = 3)
        if (parts.size != 3) continue
        val id = canonicalBlocklistId(parts[0])
        val atMs = parts[1].trim().toLongOrNull() ?: continue
        if (id.isBlank() || !seen.add(id)) continue
        out += BlocklistEntry(id, parts[2].trim(), atMs)
    }
    return out
}
