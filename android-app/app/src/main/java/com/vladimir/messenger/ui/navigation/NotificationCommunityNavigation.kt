package com.vladimir.messenger.ui.navigation

/**
 * Routes for a community-message notification. Channel comments are displayed
 * by GroupChatScreen, but their natural parent is the channel post feed so Back
 * returns to posts before leaving the community.
 */
internal fun notificationCommunityRoutes(
    communityId: String,
    topicId: String?,
    isChannel: Boolean,
): List<String> {
    val topic = topicId?.takeIf { it.isNotBlank() }
    return when {
        isChannel && topic != null -> listOf(
            Screen.Channel.createRoute(communityId),
            Screen.GroupChat.createTopicRoute(communityId, topic),
        )
        isChannel -> listOf(Screen.Channel.createRoute(communityId))
        topic != null -> listOf(Screen.GroupChat.createTopicRoute(communityId, topic))
        else -> listOf(Screen.GroupChat.createRoute(communityId))
    }
}
