package com.vladimir.messenger.data.swarm

/**
 * Самоконтроль нагрузки: сколько CPU процессу разрешено в фоне и когда притормозить.
 *
 * Владелец 2026-11-24: «Нужно сделать так, чтобы слабые телефоны не замечали
 * нагрузку приложения. А если поставил в настройках что я сервер — работал бы и
 * выполнял весь процесс, но тоже чтобы себя контролировал и не перенапрягался».
 *
 * Почему одним «Экономным» режимом не обойтись. Отчёт CUBOT KINGKONG X от
 * 2026-11-24 21:04 (v11.74.567, 1 ч 24 мин, Wi-Fi, разряд, «Я сервер» = выкл):
 * `background_cpu_percent_one_core=120.0` — телефон занят больше одного ядра
 * ВСЮ сессию, при этом своей переписки в сессии не было. Серверному телефону
 * (владелец включил роль сам) нельзя просто «выключить работу»: он должен
 * разбирать и пересылать чужое. Значит нужен не выключатель, а бюджет: работаем
 * полностью, пока укладываемся в него, и уступаем, когда перестали.
 *
 * Здесь только числа и решение (чистый Kotlin, проверяется JVM-тестом). Само
 * измерение — в `ForeignTransitGovernor`, применение флага — в
 * [ForeignTransitPolicy].
 */
object LoadGovernor {

    /**
     * Бюджет фоновой работы, % одного ядра.
     *
     * Слабый телефон: 15 % — четверть того, что показывал отчёт CUBOT (120 %),
     * и примерно столько стоит обычное «спокойное» приложение с сетью.
     * Обычный телефон: 25 %.
     *
     * Сервер: 60 %. Не 120 % — серверная роль объясняет работу, но не отменяет
     * телефон: при 120 % устройство греется и разряжается даже на зарядке, а
     * отчёт 21:04 снят именно на «зарядке и Wi-Fi».
     */
    const val BUDGET_PERCENT_WEAK = 15
    const val BUDGET_PERCENT_NORMAL = 25
    const val BUDGET_PERCENT_SERVER = 60

    /**
     * Ниже этого заряда серверный телефон тоже уступает (не на зарядке).
     *
     * Роль роли, но если человек не поставил телефон на питание, чужой трафик
     * не должен съесть последние проценты: свои сообщения важнее пересылки.
     */
    const val SERVER_MIN_BATTERY_PERCENT = 15

    /**
     * Тепловое состояние, при котором уступают все режимы.
     *
     * `PowerManager.THERMAL_STATUS_SEVERE` (3) и выше: Android уже режет частоты,
     * и добавленная работа превращается в нагрев, а не в доставку.
     */
    const val THERMAL_LIMIT = 3

    /** Сколько держать паузу после срабатывания бюджета — замеры дешевле пауз. */
    const val COOLDOWN_MS = 5 * 60_000L

    /** С какого момента окно замера считается осмысленным. */
    const val MIN_WINDOW_MS = 60_000L

    /** Бюджет для этого телефона и режима. */
    fun budgetPercent(serverMode: Boolean, weakDevice: Boolean): Int = when {
        serverMode -> BUDGET_PERCENT_SERVER
        weakDevice -> BUDGET_PERCENT_WEAK
        else -> BUDGET_PERCENT_NORMAL
    }

    /**
     * Слабый ли телефон по памяти.
     *
     * Берём только память: `isLowRamDevice` на Android 8+ означает «≤ 2 ГБ» и
     * не зависит от прошивки. Число ядер сюда не подмешиваем — отчёт от
     * 2026-11-24 снят на четырёхъядерном CUBOT, который по ядрам «обычный»,
     * а по факту занимал 120 % ядра.
     */
    fun isWeakDevice(lowRamDevice: Boolean): Boolean = lowRamDevice

    /** Что решили на этот опрос. */
    enum class Action {
        /** Работаем как обычно. */
        HOLD,

        /** Уступить: перестать держать и пересылать чужое, пока не станет легче. */
        YIELD,
    }

    /** Снимок для решения: всё уже посчитано вызывающей стороной. */
    data class Sample(
        /** Сколько CPU процесса ушло за окно, мс. */
        val cpuMs: Long,
        /** Длина окна по часам без глубокого сна, мс. */
        val windowMs: Long,
        val serverMode: Boolean,
        val weakDevice: Boolean,
        val batteryPercent: Int,
        val charging: Boolean,
        val thermalStatus: Int,
    )

    /** Нагрузка окна в процентах одного ядра (0, если окно ещё не набралось). */
    fun loadPercent(cpuMs: Long, windowMs: Long): Int {
        if (windowMs < MIN_WINDOW_MS || cpuMs <= 0L) return 0
        return ((cpuMs * 100) / windowMs).toInt().coerceAtLeast(0)
    }

    /**
     * Решение «держать или уступить» с причиной для отчёта.
     *
     * Порядок причин неслучаен: сначала то, что человек почувствует (заряд,
     * нагрев), и только потом бюджет. Иначе серверный телефон с 3 % заряда
     * продолжал бы пересылку «потому что укладывается в 60 %».
     */
    fun decide(sample: Sample): Decision {
        if (!sample.charging && sample.batteryPercent in 0 until SERVER_MIN_BATTERY_PERCENT) {
            return Decision(Action.YIELD, "заряд ${sample.batteryPercent}% и не на зарядке")
        }
        if (sample.thermalStatus >= THERMAL_LIMIT) {
            return Decision(Action.YIELD, "телефон перегрет (тепловой статус ${sample.thermalStatus})")
        }
        val budget = budgetPercent(sample.serverMode, sample.weakDevice)
        val load = loadPercent(sample.cpuMs, sample.windowMs)
        if (load <= 0) return Decision(Action.HOLD, "окно замера ещё короче минуты")
        if (load > budget) {
            return Decision(Action.YIELD, "нагрузка ${load}% выше бюджета ${budget}%")
        }
        return Decision(Action.HOLD, "нагрузка ${load}% в бюджете ${budget}%")
    }

    /** Решение и его причина; причина идёт в отчёт без чисел переписки. */
    data class Decision(val action: Action, val reason: String)
}
