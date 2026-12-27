package com.vladimir.messenger.ui.screens.groups

import androidx.compose.runtime.Composable
import com.vladimir.messenger.ui.screens.library.LibrarySection
import com.vladimir.messenger.ui.screens.library.MediaLibraryBody

/**
 * Вкладки «Медиа» и «Файлы» страницы группы — как в Telegram: то, что уже
 * лежит на этом телефоне из групповых файлов, открывается сразу и удаляется
 * только руками владельца. Тело общее с отдельной медиатекой
 * (`media_library`), groupId подхватывает сама вьюмодель из аргументов
 * навигации страницы группы. Вынесено из `GroupAdminScreen` (потолок строк).
 */

/** Вкладка «Медиа»: фотографии и видео группы сеткой. */
@Composable
internal fun GroupSharedMediaTab() {
    MediaLibraryBody(section = LibrarySection.MEDIA)
}

/** Вкладка «Файлы»: документы группы списком. */
@Composable
internal fun GroupSharedFilesTab() {
    MediaLibraryBody(section = LibrarySection.FILES)
}
