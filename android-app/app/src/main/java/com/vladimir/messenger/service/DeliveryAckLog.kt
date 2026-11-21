package com.vladimir.messenger.service

import android.util.Log

/**
 * Ограниченный журнал подтверждений доставки.
 *
 * Зачем. Каждое подтверждение раньше печаталось строкой в logcat. В отчёте
 * `сервер7` (2026-11-21) таких строк были тысячи: `ACK без локальной строки
 * 2 234`, и каждая — отдельная запись под замком журнала. Само по себе
 * подтверждение полезно, но строка «ничего не изменилось» не сообщает ничего,
 * кроме «эта строка уже завершена или её нет на этом телефоне».
 *
 * Здесь остаются ровно те случаи, которые стоит увидеть: подтверждение без
 * локальной строки (в отчёте это отдельный счётчик) и первое подтверждение
 * после тишины. Остальные считаются и молчат.
 */
internal object DeliveryAckLog {
    private const val TAG = "CoreServerService"
    private const val MATCHED_LOG_EVERY = 500L
    private const val UNMATCHED_LOG_EVERY = 100L

    private var matched = 0L
    private var unmatched = 0L

    @Synchronized
    fun noteMatched() {
        matched += 1
        if (matched % MATCHED_LOG_EVERY == 0L) {
            Log.i(TAG, "📬 delivery ACKs matched so far: $matched")
        }
    }

    @Synchronized
    fun noteUnmatched(messageId: String) {
        unmatched += 1
        if (unmatched == 1L || unmatched % UNMATCHED_LOG_EVERY == 0L) {
            Log.i(
                TAG,
                "📬 direct delivery ACK with no local row: msgId=$messageId total=$unmatched",
            )
        }
    }
}
