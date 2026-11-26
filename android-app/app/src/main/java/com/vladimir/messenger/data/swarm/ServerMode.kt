package com.vladimir.messenger.data.swarm

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Режим «Я сервер» (раунд 215).
 *
 * По умолчанию выключен: серверная роль и хранение/раздача чужих данных
 * требуют явного выбора владельца телефона. При выключенном режиме телефон
 * работает абонентом; собственные сообщения и файлы продолжают отправляться.
 * Включение роли сохраняется как явное предпочтение и не сбрасывается при
 * обновлении приложения.
 *
 * ВКЛ: телефон может хранить чужие файлы на хранении для контактов не в сети,
 * раздавать тяжёлые файлы сообществ и БРАТЬ ВХОДЯЩИЕ ЧУЖИЕ СООБЩЕНИЯ на
 * пересылку (см. [ForeignTransitPolicy]). ВЫКЛ: чужое на хранение не берётся,
 * чужие кадры брокера отбрасываются до разбора, тяжёлое содержимое сообществ не
 * отдаётся; разрешённые лёгкие файлы и отдельные пути (например, APK-раздача)
 * управляются своими политиками.
 *
 * Зарядка и Wi-Fi сами по себе роль не включают (владелец 2026-11-25): телефон на
 * зарядке в Wi-Fi должен работать так же спокойно, как на батарее.
 *
 * Хранится в p2p_prefs под ключом im_the_server. Чтение [isEnabled] -
 * каждый раз из prefs (дёшево, решения принимаются на каждый запрос без
 * подписок); [enabled] - поток для настроек.
 */
object ServerMode {
    private const val PREFS = "p2p_prefs"
    private const val KEY = "im_the_server"

    /**
     * Раунд 217 (финальная семантика владельца): черта «лёгкого». Абонент
     * («Я сервер»=ВЫКЛ) раздаёт другим только лёгкие файлы - маленькие
     * документы и стикеры; тяжёлое (картинки, видео, гифки, большие файлы)
     * не пересылает. Текст, резервные копии и APK обновлений несут все
     * (у них свои пути, этот предел их не задевает).
     */
    const val LIGHT_SERVE_MAX_BYTES: Long = 2L * 1024 * 1024

    private val _enabled = MutableStateFlow(ServerModePolicy.DEFAULT_ENABLED)

    /** Текущий режим для экрана настроек. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    @Volatile
    private var initialized = false

    /** Прочитать сохранённый режим. Безопасно звать многократно. */
    fun init(context: Context) {
        if (initialized) return
        _enabled.value = currentValue(context)
        initialized = true
    }

    /** Из настроек: пишет в prefs и действует сразу (следующий запрос уже по-новому). */
    fun set(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY, value).apply()
        _enabled.value = value
        initialized = true
        // От этого флага зависит, берём ли мы чужие сообщения. Применяем сразу:
        // иначе выключатель ждал бы очередного опроса обстановки (30-120 с), и
        // человек, только что выключивший роль, ещё две минуты платил бы за
        // чужой трафик (отчёт 2026-11-25 07:25).
        runCatching { com.vladimir.messenger.data.RustBridge.refreshOnlineHelperPolicy() }
        runCatching {
            val app = context.applicationContext
            (app as? com.vladimir.messenger.MessengerApplication)?.refreshServerBackgroundWork()
            if (value || !com.vladimir.messenger.service.ClientPushReceiveAvailability.isReady(app)) {
                com.vladimir.messenger.service.EmergencyKeepAlive.scheduleWatchdog(app)
            } else {
                com.vladimir.messenger.service.EmergencyKeepAlive.cancel(app)
            }
            if (value) {
                com.vladimir.messenger.worker.IncomingNotificationRecoveryWorker.schedule(app)
                if (com.vladimir.messenger.data.push.PushServiceLocator.enabled(app)) {
                    com.vladimir.messenger.worker.PushWakeRecoveryWorker.install(app)
                } else {
                    com.vladimir.messenger.worker.PushWakeRecoveryWorker.cancel(app)
                }
            } else {
                com.vladimir.messenger.worker.IncomingNotificationRecoveryWorker.cancelPeriodic(app)
                com.vladimir.messenger.worker.PushWakeRecoveryWorker.cancel(app)
            }
        }
    }

    /**
     * Решение на месте: читать prefs каждый раз - дёшево, а подписки и
     * приёмники не нужны (тот же приём, что у SwarmSettings/бюджета).
     */
    fun isEnabled(context: Context): Boolean = currentValue(context)

    private fun currentValue(context: Context): Boolean {
        val preferences = prefs(context)
        val stored = if (preferences.contains(KEY)) preferences.getBoolean(KEY, false) else null
        return ServerModePolicy.enabled(stored)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
