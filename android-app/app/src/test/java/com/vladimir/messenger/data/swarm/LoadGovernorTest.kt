package com.vladimir.messenger.data.swarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Самоконтроль нагрузки: бюджет и решение «уступить» (см. [LoadGovernor]).
 *
 * Повод — отчёт CUBOT KINGKONG X от 2026-11-24 21:04 (v11.74.567, 1 ч 24 мин,
 * Wi-Fi, разряд, «Я сервер» выключен): `background_cpu_percent_one_core=120.0`,
 * своей переписки в сессии ноль. Владелец: слабый телефон не должен замечать
 * нагрузку, а серверный — работать полностью, но с самоконтролем.
 */
class LoadGovernorTest {

    private fun sample(
        cpuMs: Long = 6_000,
        windowMs: Long = 60_000,
        serverMode: Boolean = false,
        weakDevice: Boolean = false,
        batteryPercent: Int = 80,
        charging: Boolean = true,
        thermalStatus: Int = 0,
    ) = LoadGovernor.Sample(
        cpuMs = cpuMs,
        windowMs = windowMs,
        serverMode = serverMode,
        weakDevice = weakDevice,
        batteryPercent = batteryPercent,
        charging = charging,
        thermalStatus = thermalStatus,
    )

    @Test
    fun `budgets differ between weak phone, ordinary phone and server`() {
        assertEquals(15, LoadGovernor.budgetPercent(serverMode = false, weakDevice = true))
        assertEquals(25, LoadGovernor.budgetPercent(serverMode = false, weakDevice = false))
        assertEquals(60, LoadGovernor.budgetPercent(serverMode = true, weakDevice = false))
        // Серверный режим на слабом телефоне — всё равно серверный бюджет:
        // человек выбрал роль осознанно.
        assertEquals(60, LoadGovernor.budgetPercent(serverMode = true, weakDevice = true))
    }

    @Test
    fun `load is a share of one core and ignores an empty window`() {
        assertEquals(10, LoadGovernor.loadPercent(cpuMs = 6_000, windowMs = 60_000))
        assertEquals(120, LoadGovernor.loadPercent(cpuMs = 72_000, windowMs = 60_000))
        assertEquals("окно короче минуты — не решение", 0, LoadGovernor.loadPercent(5_000, 900))
    }

    @Test
    fun `a burned core on a phone is above any budget`() {
        // Ровно то, что показывал отчёт: 120 % ядра.
        val decision = LoadGovernor.decide(sample(cpuMs = 72_000, windowMs = 60_000))
        assertEquals(LoadGovernor.Action.YIELD, decision.action)
        assertTrue(decision.reason.contains("120"))
    }

    @Test
    fun `weak phone yields where an ordinary phone still works`() {
        // 20 % ядра: обычный телефон в бюджете (25), слабый — уже нет (15).
        val ordinary = LoadGovernor.decide(sample(cpuMs = 12_000, weakDevice = false))
        val weak = LoadGovernor.decide(sample(cpuMs = 12_000, weakDevice = true))
        assertEquals(LoadGovernor.Action.HOLD, ordinary.action)
        assertEquals(LoadGovernor.Action.YIELD, weak.action)
    }

    @Test
    fun `server works through what a phone would already drop`() {
        // 40 % ядра: обычному телефону уже много, серверу — в бюджет 60 %.
        assertEquals(LoadGovernor.Action.YIELD, LoadGovernor.decide(sample(cpuMs = 24_000)).action)
        assertEquals(
            LoadGovernor.Action.HOLD,
            LoadGovernor.decide(sample(cpuMs = 24_000, serverMode = true)).action,
        )
    }

    @Test
    fun `battery and heat stop even the server`() {
        val emptyBattery = LoadGovernor.decide(
            sample(cpuMs = 1_000, serverMode = true, batteryPercent = 3, charging = false),
        )
        assertEquals(LoadGovernor.Action.YIELD, emptyBattery.action)
        assertTrue(emptyBattery.reason.contains("заряд"))
        // На зарядке тот же низкий заряд — не причина уступать.
        assertEquals(
            LoadGovernor.Action.HOLD,
            LoadGovernor.decide(sample(cpuMs = 1_000, serverMode = true, batteryPercent = 3, charging = true)).action,
        )
        val hot = LoadGovernor.decide(sample(cpuMs = 1_000, serverMode = true, thermalStatus = 3))
        assertEquals(LoadGovernor.Action.YIELD, hot.action)
        assertTrue(hot.reason.contains("перегрет"))
    }

    @Test
    fun `low ram device is the weak one`() {
        assertTrue(LoadGovernor.isWeakDevice(lowRamDevice = true))
        assertFalse(LoadGovernor.isWeakDevice(lowRamDevice = false))
    }
}
