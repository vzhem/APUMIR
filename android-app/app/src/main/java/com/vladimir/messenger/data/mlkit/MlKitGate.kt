package com.vladimir.messenger.data.mlkit

import android.content.Context
import android.util.Log

/**
 * Разрешение на инициализацию ML Kit: только в процессе, где уже был экран, и
 * только вручную — провайдер ML Kit из манифеста удалён.
 *
 * Зачем удалён провайдер. ML Kit поднимает себя через собственный провайдер
 * (`MlKitInitProvider`) в момент установки провайдеров процесса. Android умеет
 * ставить провайдер ПОЗЖЕ запуска процесса — через `handleInstallProvider` —
 * и тогда, если ML Kit в этом процессе уже работал, провайдер падает на
 * `IllegalStateException: MlKitContext is already initialized`, а вместе с ним
 * умирает весь процесс: `Unable to get provider
 * com.google.mlkit.common.internal.MlKitInitProvider`, `reason=crash`. Так был
 * потерян входящий сигнал в отчёте `сервер1` (2026-11-21, 18:26) и в отчётах
 * до него.
 *
 * Лечение по документации Google: объявить провайдер удалённым
 * (`tools:node="remove"` в манифесте) и поднимать контекст самому, один раз,
 * под нашим же замком — [ready]. Тогда повторной установки провайдера не
 * бывает вовсе, и «уже инициализирован» невозможно по построению.
 *
 * Второе правило — экран. Процесс, поднятый фоном (сигнал, задача, служба) и ни
 * разу не показавший экран, ML Kit не трогает: модели инициализируются лениво и
 * стоят памяти, а переводить и резать фон в фоне всё равно нечего.
 */
internal object MlKitGate {

    private const val TAG = "MlKitGate"

    /** Ставится первым же показанным экраном ЭТОГО процесса. */
    @Volatile
    private var screenSeen = false

    /** Контекст ML Kit поднят (или поднимался и уже был поднят кем-то). */
    @Volatile
    private var initialised = false

    /** Активность показана: с этого момента ML Kit поднимать безопасно. */
    fun noteScreen() {
        screenSeen = true
    }

    /**
     * Можно ли трогать ML Kit в этом процессе.
     *
     * Значение только растёт: процесс, где экран был, остаётся «с экраном» и
     * после сворачивания.
     */
    fun mayInitialise(): Boolean = screenSeen

    /**
     * Поднять контекст ML Kit, если это ещё не сделано, и сказать, можно ли
     * после этого звать `getClient()`.
     *
     * Вызывается на каждом пути к ML Kit перед созданием клиента. Повторные
     * вызовы бесплатны: [initialised] проверяется без блокировки.
     */
    fun ready(context: Context?): Boolean {
        if (context == null || !screenSeen) return false
        if (initialised) return true
        synchronized(this) {
            if (initialised) return true
            return try {
                com.google.mlkit.common.MlKit.initialize(context.applicationContext)
                initialised = true
                true
            } catch (error: IllegalStateException) {
                // Контекст уже поднят (например, обновлением библиотеки):
                // это не ошибка, клиенты работать смогут.
                initialised = true
                Log.i(TAG, "ML Kit context was already initialised: ${error.message}")
                true
            } catch (error: Exception) {
                Log.w(TAG, "ML Kit init failed: ${error.javaClass.simpleName}: ${error.message}")
                false
            }
        }
    }

    /** Одна строка в logcat: функция ML не поднялась и почему. */
    fun refusal(tag: String, feature: String) {
        Log.w(tag, "$feature skipped: no screen in this process, ML Kit init stays deferred")
    }
}
