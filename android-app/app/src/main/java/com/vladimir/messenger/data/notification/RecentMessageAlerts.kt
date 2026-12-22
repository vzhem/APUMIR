package com.vladimir.messenger.data.notification

import android.content.Context
import java.security.MessageDigest

/**
 * Память «об этом тексте уже звенело»: один и тот же текст одного отправителя
 * в одном чате не оповещает повторно, пока его продолжают доставлять заново.
 *
 * История (владелец, 2026-12-22): «от SERVER21 приходит уведомление о
 * непрочитанном сообщении уже седьмой раз». Старая версия на той стороне
 * пересылает одно и то же сообщение новыми конвертами (новый id строки на
 * каждую доставку), и каждая копия звенела как новая. Окно скользящее: каждая
 * копия продлевает тишину, поэтому непрерывная пересылка не звенит никогда,
 * а через [WINDOW_MS] после последней копии тот же текст снова считается
 * новым (намеренные повторы «да»/«да» всё же услышаны).
 *
 * Компромисс осознанный: намеренное второе одинаковое сообщение в пределах
 * окна не звенит (строка и счётчик непрочитанных при этом сохраняются).
 */
internal object RecentMessageAlerts {
    /** Сколько тишины продлевает каждая повторная копия того же текста. */
    internal const val WINDOW_MS = 15L * 60 * 1000
    internal const val MAX_ENTRIES = 128
    private const val PREFS = "apu_recent_message_alerts_v1"
    private const val KEY = "entries"

    /** Итог проверки: звенеть ли и каким стало состояние памяти. */
    internal data class Verdict(val isNew: Boolean, val entries: String)

    /**
     * true - текст впервые за окно: звенеть. false - повтор: показать плашку
     * без звука. Вызывать только в момент реального оповещения.
     */
    fun isNew(context: Context, chatId: String, senderId: String, content: String): Boolean {
        val key = fingerprint(chatId, senderId, content)
        synchronized(this) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val verdict = evaluate(prefs.getString(KEY, "") ?: "", key, System.currentTimeMillis())
            prefs.edit().putString(KEY, verdict.entries).apply()
            return verdict.isNew
        }
    }

    /** Чистая проверка окна; видна тестам, чтобы не тянуть SharedPreferences. */
    internal fun evaluate(
        raw: String,
        key: String,
        now: Long,
        windowMs: Long = WINDOW_MS,
        maxEntries: Int = MAX_ENTRIES,
    ): Verdict {
        val kept = LinkedHashMap<String, Long>()
        raw.split(';').forEach { item ->
            val separator = item.lastIndexOf('|')
            if (separator <= 0) return@forEach
            val timestamp = item.substring(separator + 1).toLongOrNull() ?: return@forEach
            if (now - timestamp <= windowMs) kept[item.substring(0, separator)] = timestamp
        }
        val previous = kept[key]
        kept[key] = now
        while (kept.size > maxEntries) kept.remove(kept.keys.first())
        return Verdict(
            isNew = previous == null || now - previous > windowMs,
            entries = kept.entries.joinToString(";") { "${it.key}|${it.value}" },
        )
    }

    internal fun fingerprint(chatId: String, senderId: String, content: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$chatId\u0000$senderId\u0000$content".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }
}
