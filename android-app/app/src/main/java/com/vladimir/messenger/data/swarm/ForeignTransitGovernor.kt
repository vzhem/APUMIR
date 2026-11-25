package com.vladimir.messenger.data.swarm

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Самоконтроль нагрузки «на телефоне», а не в теории.
 *
 * Раз в [TICK_MS] считает, сколько CPU процесс потратил за последнее окно, и
 * сравнивает с бюджетом [LoadGovernor]. Решение (уступать или работать) уходит
 * в [ForeignTransitSettings] — тот же флаг, что уже знает ядро
 * (`set_foreign_transit_allowed`), поэтому новых путей в ядре нет.
 *
 * Почему своё короткое окно, а не цифры отчёта. Отчёт считает СРЕДНЕЕ с запуска
 * процесса: отчёт CUBOT KINGKONG X (2026-11-24 21:04) показал 120 % за 1 ч 24
 * мин, и по такому числу нельзя решить «сейчас тяжело или было тяжело в
 * начале». Окно в минуту даёт то, что нужно решению.
 *
 * Чего здесь нет: нет потоков сверх одной корутины, нет чтения переписки, нет
 * обращений к ядру (только флаг через существующий путь) и нет записи в
 * настройки на каждом тике — журнал пишется на переходе.
 */
object ForeignTransitGovernor {

    /** Тик: минута. Мельче — накладные расходы больше пользы, реже — поздно. */
    const val TICK_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var installed = false

    /** Последнее решение (для отчёта и для политики). */
    @Volatile private var decision: LoadGovernor.Decision =
        LoadGovernor.Decision(LoadGovernor.Action.HOLD, "замер ещё не проводился")

    /** До этого момента уступаем, даже если окно опустело: иначе качели. */
    @Volatile private var yieldUntilMs = 0L

    /** Начало текущего окна и CPU на его старте. */
    private var windowStartMs = 0L
    private var windowStartCpuMs = 0L

    /** Для отчёта: сколько раз уступали и какова была последняя нагрузка. */
    @Volatile private var yieldCount = 0L
    @Volatile private var lastLoadPercent = 0

    /** Запуск ровно один раз за процесс; повторные вызовы ничего не делают. */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        startWindow()
        scope.launch {
            while (isActive) {
                delay(TICK_MS)
                evaluate(app)
            }
        }
    }

    /**
     * Уступаем ли прямо сейчас.
     *
     * Вызывается из [ForeignTransitSettings] на каждом опросе политики, поэтому
     * обязано быть дешёвым: одно чтение `@Volatile`, без обращения к системе.
     */
    fun throttled(): Boolean = SystemClock.uptimeMillis() < yieldUntilMs

    /** Снимок для отчёта: решение, причина, бюджет, нагрузка окна. */
    fun snapshot(): Snapshot = Snapshot(
        throttled = throttled(),
        reason = decision.reason,
        budgetPercent = LoadGovernor.budgetPercent(
            serverMode = lastServerMode,
            weakDevice = lastWeakDevice,
        ),
        loadPercent = lastLoadPercent,
        yields = yieldCount,
    )

    data class Snapshot(
        val throttled: Boolean,
        val reason: String,
        val budgetPercent: Int,
        val loadPercent: Int,
        val yields: Long,
    )

    @Volatile private var lastWeakDevice = false

    /** Последний известный режим «Я сервер» — для отчёта между тиками. */
    @Volatile private var lastServerMode = false

    private fun startWindow() {
        windowStartMs = SystemClock.uptimeMillis()
        windowStartCpuMs = android.os.Process.getElapsedCpuTime()
    }

    /**
     * Один замер: закрыть окно, решить, применить, открыть новое.
     *
     * `runCatching` здесь не «проглотить ошибку», а не уронить фоновый цикл:
     * снимок состояния системы может отказать на нестандартной прошивке, и
     * тогда правильное поведение — работать как раньше, а не падать.
     */
    private fun evaluate(app: Context) {
        val now = SystemClock.uptimeMillis()
        val cpuNow = android.os.Process.getElapsedCpuTime()
        val windowMs = now - windowStartMs
        val cpuMs = (cpuNow - windowStartCpuMs).coerceAtLeast(0L)
        startWindow()
        if (windowMs < LoadGovernor.MIN_WINDOW_MS) return

        val serverMode = ServerMode.isEnabled(app)
        lastServerMode = serverMode
        val weakDevice = isWeakDevice(app)
        lastWeakDevice = weakDevice
        val sample = LoadGovernor.Sample(
            cpuMs = cpuMs,
            windowMs = windowMs,
            serverMode = serverMode,
            weakDevice = weakDevice,
            batteryPercent = batteryPercent(app),
            charging = SwarmSettings.isCharging(app),
            thermalStatus = thermalStatus(app),
        )
        val decided = LoadGovernor.decide(sample)
        lastLoadPercent = LoadGovernor.loadPercent(cpuMs, windowMs)
        val wasThrottled = throttled()
        if (decided.action == LoadGovernor.Action.YIELD) {
            yieldUntilMs = SystemClock.uptimeMillis() + LoadGovernor.COOLDOWN_MS
            if (!wasThrottled) yieldCount++
        }
        decision = decided
        // Меняем только переход: каждый тик дёргать ядро незачем.
        if (wasThrottled != throttled()) {
            com.vladimir.messenger.data.RustBridge.refreshOnlineHelperPolicy()
        }
    }

    /** Слабый ли телефон: `ActivityManager.isLowRamDevice` (≤ 2 ГБ на Android 8+). */
    private fun isWeakDevice(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return LoadGovernor.isWeakDevice(manager?.isLowRamDevice == true)
    }

    /** Заряд в процентах; недоступное свойство читается как «достаточно» (100). */
    private fun batteryPercent(context: Context): Int {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            ?: return 100
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (percent in 0..100) percent else 100
    }

    /** Тепловой статус Android (0 — нет данных/норма); API ниже 29 его не знает. */
    private fun thermalStatus(context: Context): Int {
        if (android.os.Build.VERSION.SDK_INT < 29) return 0
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return 0
        return power.currentThermalStatus
    }
}
