package com.vladimir.messenger.ui.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Задача 78: один раз прыгнуть ленте к элементу по ключу [key] — глубокая
 * ссылка «открыть место в APU». Ждёт, пока элемент появится в загруженном
 * списке ([index] >= 0), прокручивает к нему и больше не вмешивается.
 * Без ключа (null) ничего не делает.
 */
@Composable
fun JumpToItemOnce(key: Any?, index: () -> Int, scroll: suspend (Int) -> Unit) {
    var done by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, done) {
        if (key == null || done) return@LaunchedEffect
        val found = withTimeoutOrNull(15_000) { snapshotFlow { index() }.first { it >= 0 } } ?: -1
        if (found >= 0) {
            scroll(found)
            done = true
        }
    }
}
