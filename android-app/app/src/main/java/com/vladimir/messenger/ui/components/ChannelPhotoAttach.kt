package com.vladimir.messenger.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Фото к посту канала: снять камерой и поправить перед публикацией
 * (владелец 2026-12-24: «Нужно сделать и в группах и в каналах. Нужно чтобы
 * это было доступно с третьего ранга»).
 *
 * В канале фото живёт не файлом, а строкой в самом посте, поэтому готовый
 * кадр не отправляется, а ужимается и отдаётся экрану — тот добавляет его к
 * списку картинок поста. Подписью служит сам текст поста.
 *
 * Всё в одном месте, потому что `ChannelScreen.kt` под потолком god-файлов:
 * экрану хватает одной строки.
 */
@Composable
fun rememberChannelPhotoAttach(
    room: () -> Int,
    onEncoded: (String) -> Unit,
    onFailed: () -> Unit,
): ChatPhotoAttachState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val encoded by androidx.compose.runtime.rememberUpdatedState(onEncoded)
    val failed by androidx.compose.runtime.rememberUpdatedState(onFailed)
    val roomNow by androidx.compose.runtime.rememberUpdatedState(room)
    return rememberChatPhotoAttach(
        onReady = {},
        onComposed = { composed ->
            if (roomNow() <= 0) {
                failed()
            } else {
                scope.launch {
                    val line = withContext(Dispatchers.IO) {
                        com.vladimir.messenger.util.InlineImage.encodeForPost(composed.bytes)
                    }
                    if (line != null) encoded(line) else failed()
                }
            }
        },
    ).also { it.context = context }
}
