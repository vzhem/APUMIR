package com.vladimir.messenger.ui.screens.chat

/**
 * Порядок строк главного экрана и слияние уже упорядоченных списков.
 * Вынесено из `ChatListViewModel.kt` (потолок god-файла): чистые функции
 * без состояния, поведение не меняется.
 */

/** Main-inbox order: pinned conversations first, then activity time. */
internal fun compareInboxItems(left: InboxItem, right: InboxItem): Int {
    if (left.isPinned != right.isPinned) return if (left.isPinned) -1 else 1

    val leftPrimary = if (left.isPinned) left.pinnedAtMs ?: 0L else left.sortKey
    val rightPrimary = if (right.isPinned) right.pinnedAtMs ?: 0L else right.sortKey
    val primaryOrder = rightPrimary.compareTo(leftPrimary)
    if (primaryOrder != 0) return primaryOrder

    val activityOrder = right.sortKey.compareTo(left.sortKey)
    if (activityOrder != 0) return activityOrder
    return stableInboxKey(left).compareTo(stableInboxKey(right))
}

internal fun stableInboxKey(item: InboxItem): String = when (item) {
    is InboxItem.Personal -> "chat:" + item.chat.id
    is InboxItem.Group -> "group:" + item.group.id
}

/**
 * Merge two already ordered lists with the same pinned/activity comparator.
 * This avoids sorting the combined list a second time.
 */
internal fun mergeInboxItems(a: List<InboxItem>, b: List<InboxItem>): List<InboxItem> {
    if (a.isEmpty()) return b
    if (b.isEmpty()) return a
    val out = ArrayList<InboxItem>(a.size + b.size)
    var i = 0
    var j = 0
    while (i < a.size && j < b.size) {
        if (compareInboxItems(a[i], b[j]) <= 0) out.add(a[i++]) else out.add(b[j++])
    }
    while (i < a.size) out.add(a[i++])
    while (j < b.size) out.add(b[j++])
    return out
}
