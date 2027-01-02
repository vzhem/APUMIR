package com.vladimir.messenger.data.forward

import android.content.Context
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.data.repository.forwardFriendUsernames
import com.vladimir.messenger.ui.components.ForwardKind
import com.vladimir.messenger.ui.components.ForwardTarget
import com.vladimir.messenger.ui.components.ForwardTopic
import com.vladimir.messenger.util.ForwardMarker

/**
 * Цели пересылки и переход по источнику пересылки. Раньше эти три функции
 * лежали копиями в GroupChatViewModel, ChatDetailViewModel и ChannelViewModel
 * (identical bodies); теперь ViewModel только делегируют сюда.
 */
class ForwardResolver(
    private val chatRepository: ChatRepository,
    private val groupRepository: GroupRepository,
    private val appContext: Context,
) {
    suspend fun forwardTargets(): List<ForwardTarget> {
        val nicks = chatRepository.forwardFriendUsernames()
        val friends = chatRepository.forwardFriends().map {
            ForwardTarget(ForwardKind.FRIEND, it.id, it.contactName, subtitle = nicks[it.contactId].orEmpty())
        }
        val groups = groupRepository.forwardGroups().map {
            ForwardTarget(
                ForwardKind.GROUP,
                it.id,
                it.title,
                it.isChannel,
            )
        }
        return friends + groups
    }

    suspend fun forwardTopics(groupId: String): List<ForwardTopic> =
        groupRepository.forwardTopics(groupId).map {
            com.vladimir.messenger.ui.components.ForwardTopic(it.id, it.name, it.iconEmoji)
        }

    suspend fun resolveForwardTap(ref: ForwardMarker.Ref): ForwardMarker.Open {
        return if (!ref.isGroup) {
            val chat = chatRepository.forwardChatByContact(ref.id)
            if (chat == null) {
                ForwardMarker.Open.Missing(appContext.getString(R.string.cd_no_contact))
            } else {
                ForwardMarker.Open.Chat(chat.id, chat.contactName, chat.contactId)
            }
        } else {
            val group = groupRepository.forwardGroupById(ref.id)
            if (group == null || group.isLeft) {
                // Раунд 203 (владелец): вместо «недоступно» - вступить/подписаться.
                if (ref.slug.isNotBlank()) {
                    ForwardMarker.Open.Join(
                        com.vladimir.messenger.data.group.GroupInviteLinks.build(
                            ref.slug,
                            ref.id,
                            ref.ownerId.takeIf { it.isNotBlank() },
                            ref.isChannel,
                            false,
                            ref.topicId.takeIf { it.isNotBlank() },
                        )
                    )
                } else {
                    ForwardMarker.Open.Missing(appContext.getString(R.string.cd_no_invite_link))
                }
            } else {
                ForwardMarker.Open.Group(group.id, ref.topicId.takeIf { it.isNotBlank() })
            }
        }
    }
}
