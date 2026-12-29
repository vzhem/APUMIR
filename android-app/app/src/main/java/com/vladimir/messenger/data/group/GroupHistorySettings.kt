package com.vladimir.messenger.data.group

import android.content.Context

/**
 * Загружать ли старую историю при входе в группу/канал (владелец,
 * 2026-12-27): «поставить не грузить старую информацию или выбрать
 * возможность загрузить». Работает только на просьбы СВОЕГО телефона
 * ([GroupBackfill.requestPosts] / [GroupBackfill.requestGroupMessages]):
 * выключено — новичок не спрашивает старые посты и сообщения темы,
 * лента начинается с момента вступления; списки тем и состав приходят
 * как раньше (без них группу не видно). Отвечать соседям на их просьбы
 * настройка не запрещает — это уже про других людей.
 */
object GroupHistorySettings {

    private const val PREFS = "apu_group_history"
    private const val KEY_LOAD_HISTORY = "load_history"

    fun enabled(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getBoolean(KEY_LOAD_HISTORY, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOAD_HISTORY, enabled)
            .apply()
    }
}
