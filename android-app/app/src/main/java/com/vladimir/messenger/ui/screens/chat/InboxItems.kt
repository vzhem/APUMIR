package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.domain.model.Chat

/**
 * Модели строк главного экрана, вынесенные из `ChatListViewModel.kt`
 * (потолок god-файла). Поведение не меняется — тот же пакет, те же типы.
 */

/** Группа в общем списке главного экрана. */
data class InboxGroup(
    val id: String,
    val title: String,
    val preview: String?,
    val timeMs: Long?,
    val unreadCount: Int,
    val memberCount: Int,
    val isPublic: Boolean,
    /** OWNER | ADMIN | MEMBER - роль этого телефона. */
    val myRole: String,
    /** Канал открывается лентой постов, группа - общим чатом. */
    val isChannel: Boolean = false,
    /** Whether this conversation is pinned on the home inbox. */
    val isPinned: Boolean = false,
    val pinnedAtMs: Long? = null,
    /** р249: группа или канал убраны в архив. */
    val isArchived: Boolean = false,
    /** р249: звук выключен до этого времени (0 - звук включён). */
    val mutedUntilMs: Long = 0L,
) {
    /** р249: звук выключен прямо сейчас. */
    fun isMuted(nowMs: Long = System.currentTimeMillis()): Boolean = mutedUntilMs > nowMs
}

/** Строка общего списка: личный чат или группа. */
sealed interface InboxItem {
    /** Last activity time, used to order unpinned rows and break pin-time ties. */
    val sortKey: Long
    val isPinned: Boolean
    val pinnedAtMs: Long?

    data class Personal(val chat: Chat, override val sortKey: Long) : InboxItem {
        override val isPinned: Boolean get() = chat.isPinned
        override val pinnedAtMs: Long? get() = chat.pinnedAtMs
    }

    data class Group(val group: InboxGroup, override val sortKey: Long) : InboxItem {
        override val isPinned: Boolean get() = group.isPinned
        override val pinnedAtMs: Long? get() = group.pinnedAtMs
    }
}
