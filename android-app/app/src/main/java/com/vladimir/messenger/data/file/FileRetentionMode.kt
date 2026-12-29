package com.vladimir.messenger.data.file

/**
 * Режим хранения завершённого на телефоне владельца (2026-12-27) — чистый
 * держатель без Android: его читает [FileTransferRetention] (модуль без
 * Android, проверяется JVM-тестами и harness-ом чата), а значение выставляет
 * [FileRetentionSettings] из SharedPreferences при каждом чтении/записи.
 * По умолчанию — вечно (`true`): данные, уже попавшие на телефон, не
 * удаляются по сроку, пока владелец сам не почистит.
 */
object FileRetentionMode {

    @Volatile
    var keepCompletedForever: Boolean = true
}
