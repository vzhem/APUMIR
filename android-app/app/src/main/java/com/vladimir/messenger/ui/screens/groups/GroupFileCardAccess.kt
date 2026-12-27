package com.vladimir.messenger.ui.screens.groups

/**
 * Доступ карточки файла группы к локальным копиям (вынесено из
 * GroupChatViewModel: файл у потолка строк). Расширения того же пакета:
 * экран зовёт их как раньше — `viewModel.authorCopyFor(...)` и т.д.
 */

/** Моя авторская копия файла (превью картинки, «Поделиться»). */
fun GroupChatViewModel.authorCopyFor(sha256: String): java.io.File? =
    groupFiles.authorCopy(groupId, sha256)

/** Миниатюра фото для карточки: живёт дольше полной копии файла. */
fun GroupChatViewModel.previewThumbFor(
    sha256: String,
    tr: com.vladimir.messenger.data.local.entity.FileTransferEntity?,
): java.io.File? = groupFiles.previewThumbFor(groupId, sha256, tr?.let { receivedFileFor(it) })

/** Принятый файл: копия у меня (для «Открыть»/«Поделиться»). */
fun GroupChatViewModel.receivedFileFor(
    transfer: com.vladimir.messenger.data.local.entity.FileTransferEntity,
): java.io.File? = fileTransferRouter.receivedFileFor(transfer)
