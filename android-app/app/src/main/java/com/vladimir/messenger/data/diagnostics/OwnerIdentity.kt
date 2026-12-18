package com.vladimir.messenger.data.diagnostics

import android.content.Context
import com.vladimir.messenger.util.ProfileCallsign

/**
 * Метка владельца в отчёте «Логи».
 *
 * Зачем. Владелец присылает отчёты с нескольких телефонов (например, «server7»
 * и «server67»), а в отчёте было видно только модель устройства: `CUBOT
 * KINGKONG X` или `OnePlus PLR110`. Одной модели мало, чтобы отличить
 * телефоны, а разбор пяти логов сразу требует сразу понимать, чей это лог.
 *
 * Что берём: имя профиля, свой @ник и позывной (детерминированный код из
 * адреса узла). Позывной не меняется при смене ника и переустановке, поэтому
 * он же помогает понять, что переписи́ваются один и тот же человек.
 *
 * Живёт отдельным файлом, а не в `DiagnosticsReport.kt`: тот на потолке
 * god-файла, и новый код туда не пишется (правило 8 в `AGENTS.md`).
 */
object OwnerIdentity {

    private const val PREFS = "p2p_prefs"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_USERNAME = "my_username"
    private const val KEY_NODE_ID = "node_id"

    /**
     * Читаемый ярлык владельца: `server7 (@server7) · позывной APU-482-915`.
     * null, если профиль не заполнен (тогда отчёт обходится моделью устройства).
     */
    fun label(context: Context): String? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return compose(
            displayName = prefs.getString(KEY_DISPLAY_NAME, "").orEmpty(),
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
            nodeId = prefs.getString(KEY_NODE_ID, "").orEmpty(),
        )
    }

    /**
     * Дописывает ярлык к строке устройства: `CUBOT KINGKONG X · владелец
     * server7 (@server7) · позывной APU-482-915`. Так метка видна и в шапке
     * отчёта, и в разделе `[окружение]`, не добавляя ни одной строки в
     * god-файл `DiagnosticsReport.kt`.
     */
    fun attachToDevice(context: Context, device: String): String {
        val model = device.trim()
        val owner = label(context) ?: return model
        return if (model.isEmpty()) "владелец $owner" else "$model · владелец $owner"
    }

    /**
     * Чистая сборка ярлыка — без Android, поэтому проверяется JVM-тестом.
     * Порядок фиксирован: ник, имя, позывной; пустые части пропускаются.
     * Ник первым — именно по нему владелец различает телефоны («server7»,
     * «server67», «server3»), а имя может быть ФИО и само по себе не отличить.
     * Если имя совпадает с ником, оно не дублируется.
     */
    fun compose(displayName: String?, username: String?, nodeId: String?): String? {
        val name = displayName?.trim().orEmpty()
        val user = username?.trim()?.trimStart('@')?.trim().orEmpty()
        val callsign = ProfileCallsign.withPrefix(nodeId?.trim().orEmpty())
        val parts = mutableListOf<String>()
        if (user.isNotEmpty()) parts += "@$user"
        if (name.isNotEmpty() && !name.equals(user, ignoreCase = true)) parts += name
        if (callsign != null) parts += "позывной $callsign"
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}
