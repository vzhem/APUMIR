package com.vladimir.messenger.data.file

import android.content.Context

/**
 * Сколько живёт завершённое на этом телефоне (владелец, 2026-12-27):
 * «если данные попали на мой телефон, они хранятся, пока я сам не удалю
 * или не почищу». По умолчанию — вечно: уборка просроченного не трогает
 * завершённые передачи, авторские копии файлов групп и их куски раздачи,
 * а телефон продолжает отдавать файлы новичкам, пока они сами не соберут
 * полные копии. Выключение настройки возвращает прежнее правило «24 часа»
 * ([FileTransferRetention.ttlMs] для новых передач действовал всегда —
 * теперь это лишь окно приёма; срок на строке больше не приговор, решает
 * этот переключатель при уборке).
 *
 * Незавершённые передачи-потеряшки уборка чистит в обоих режимах: это не
 * данные, а мусор попыток. Чужая кастодия (CUSTODY) — тоже не мои данные,
 * у неё свой срок.
 */
object FileRetentionSettings {

    private const val PREFS = "apu_file_retention"
    private const val KEY_KEEP_FOREVER = "keep_completed_forever"

    /** Последний прочитанный/записанный режим: отчёту контекст не нужен. */
    @Volatile
    var cachedKeepForever: Boolean = true
        private set

    fun keepCompletedForever(context: Context): Boolean {
        val value = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_KEEP_FOREVER, true)
        cachedKeepForever = value
        return value
    }

    fun setKeepCompletedForever(context: Context, keepForever: Boolean) {
        cachedKeepForever = keepForever
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_FOREVER, keepForever)
            .apply()
    }
}
