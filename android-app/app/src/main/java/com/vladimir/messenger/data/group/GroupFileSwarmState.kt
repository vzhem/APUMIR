package com.vladimir.messenger.data.group

import com.vladimir.messenger.util.GroupFileMarker

/** Моя просьба о файле: у кого спрашивал, когда, сколько раз. */
internal class PendingRequest(
    val groupId: String,
    val sha256: String,
    val messageId: String,
    val info: GroupFileMarker.Info,
    val startedAtMs: Long,
    val manual: Boolean,
) {
    var askedSeed: String? = null
    var askedAtMs: Long = 0L
    var attempts: Int = 0
    /** Кого уже спрашивал в этом круге: следующий - другой сид. */
    val tried = LinkedHashSet<String>()
    /** Сиды, которые уже шлют полосы общей копии (K2): их не переспрашиваем. */
    val striping = LinkedHashSet<String>()
}

/** Чужая просьба, которую сейчас не могу выполнить (все места заняты). */
internal class WaitingRequest(
    val groupId: String,
    val sha256: String,
    val messageId: String,
    val requester: String,
    val sinceMs: Long,
    /** Проситель понимает общие манифесты (K2): отдать из общей копии, когда освободится плечо. */
    val shared: Boolean = false,
)
