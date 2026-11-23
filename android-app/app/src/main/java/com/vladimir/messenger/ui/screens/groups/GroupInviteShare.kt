package com.vladimir.messenger.ui.screens.groups

import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.ui.components.ForwardTarget
import kotlinx.coroutines.launch

/**
 * Пункт меню «Поделиться в APU»: текст с приглашением («Приглашение
 * в группу …» + ссылка) собирает экран из строк ресурсов, сюда приходит
 * готовая строка — уходит обычным сообщением в выбранную цель.
 *
 * Почему extension, а не метод: GroupChatViewModel — god-файл, потолок
 * запрещает ему расти, поэтому новый код живёт здесь. Через существующий
 * forwardMessage слать нельзя: он обернул бы приглашение в маркер
 * пересылки («↩ Переслано из …»), а приглашение — не пересылка.
 */
fun GroupChatViewModel.sendInviteTextToGroup(
    text: String,
    target: ForwardTarget,
    onResult: (Boolean) -> Unit,
) {
    viewModelScope.launch {
        val res = groupRepository.sendMessage(target.id, target.topicId ?: "", text)
        onResult(res.isSuccess)
    }
}
