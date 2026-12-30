package com.vladimir.messenger.data.link

import android.net.Uri

/**
 * Задача 78: ссылка «открыть место в APU» для расшаривания наружу.
 *
 * Когда сообщение/файл уходит через «Поделиться» в чужой мессенджер
 * (Telegram, MAX и т.п.), к нему кладётся короткая https-ссылка
 * (`https://<хост>/s/<код>`), за кодом спрятана именно эта длинная форма:
 *
 *   p2pmessenger://open?k=chat&id=<пир>&m=<сообщение>
 *   p2pmessenger://open?k=group&id=<группа>&t=<тема>&m=<сообщение>
 *   p2pmessenger://open?k=channel&id=<канал>&m=<пост>
 *
 * Нажатие по ней в чужом мессенджере: если APU установлен — приложение
 * открывается точно в том чате/теме и прыгает к сообщению; если нет —
 * страница сервиса предлагает установить APU (как у ссылок на посты).
 *
 * Форму знает и воркер (normalizeShortTarget в p2p_relay_worker.js):
 * менять обе стороны вместе.
 */
object ApuOpenLinks {

    const val PREFIX = "p2pmessenger://open?"

    private val KINDS = setOf("chat", "group", "channel")

    data class Target(
        val kind: String,
        val id: String,
        val topicId: String?,
        val messageId: String?,
    )

    fun chat(peerId: String, messageId: String?): String =
        build("chat", peerId, null, messageId)

    fun group(groupId: String, topicId: String?, messageId: String?): String =
        build("group", groupId, topicId, messageId)

    fun channel(channelId: String, messageId: String?): String =
        build("channel", channelId, null, messageId)

    private fun build(kind: String, id: String, topicId: String?, messageId: String?): String {
        val sb = StringBuilder(PREFIX).append("k=").append(kind)
            .append("&id=").append(Uri.encode(id))
        if (!topicId.isNullOrBlank()) sb.append("&t=").append(Uri.encode(topicId))
        if (!messageId.isNullOrBlank()) sb.append("&m=").append(Uri.encode(messageId))
        return sb.toString()
    }

    /** Разбор ссылки; null, если это не наша ссылка «открыть место». */
    fun parse(raw: String?): Target? {
        if (raw.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
        if (!"p2pmessenger".equals(uri.scheme, ignoreCase = true)) return null
        if (!"open".equals(uri.host, ignoreCase = true)) return null
        val kind = uri.getQueryParameter("k")?.trim() ?: return null
        if (kind !in KINDS) return null
        val id = uri.getQueryParameter("id")?.trim().orEmpty()
        if (id.isEmpty()) return null
        return Target(
            kind = kind,
            id = id,
            topicId = uri.getQueryParameter("t")?.trim()?.ifBlank { null },
            messageId = uri.getQueryParameter("m")?.trim()?.ifBlank { null },
        )
    }
}
