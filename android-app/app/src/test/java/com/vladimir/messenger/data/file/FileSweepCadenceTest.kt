package com.vladimir.messenger.data.file

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Проход обмена ключами не должен повторяться при каждом подъёме процесса.
 *
 * Отчёт владельца 2026-12-25 16:22 (CUBOT KINGKONG X, v11.74.628, сессия 37 с):
 * `файлы=10949 мс (4 раз, макс 5427 мс)` при десятках `process_start` в журнале
 * фаз — система перезапускает процесс постоянно.
 */
@RunWith(JUnit4::class)
class FileSweepCadenceTest {

    @Test
    fun aFreshInstallStillSweepsImmediately() {
        // Отметки нет — проход нужен сразу, иначе новый контакт ждал бы ключа.
        assertTrue(FileSweepCadence.helloSweepDueFor(storedAtMs = 0L, inProcessAtMs = 0L, nowMs = 1_000_000L, intervalMs = 300_000L))
    }

    @Test
    fun processRestartRightAfterASweepDoesNotRepeatIt() {
        // Вот ради этого всё и делалось: процесс подняли через 30 с, а проход
        // уже был — перебирать все чаты, контакты и группы заново не за чем.
        val sweptAt = 1_000_000L
        assertFalse(FileSweepCadence.helloSweepDueFor(storedAtMs = sweptAt, inProcessAtMs = 0L, nowMs = sweptAt + 30_000L, intervalMs = 300_000L))
    }

    @Test
    fun aRealColdStartAfterTheIntervalStillSweeps() {
        val sweptAt = 1_000_000L
        assertTrue(FileSweepCadence.helloSweepDueFor(storedAtMs = sweptAt, inProcessAtMs = 0L, nowMs = sweptAt + 300_000L, intervalMs = 300_000L))
    }

    @Test
    fun theInProcessMarkStillHoldsWithinOneProcess() {
        val now = 1_000_000L
        assertFalse(FileSweepCadence.helloSweepDueFor(storedAtMs = 0L, inProcessAtMs = now - 10_000L, nowMs = now, intervalMs = 300_000L))
    }

    @Test
    fun clockGoingBackwardsDoesNotBlockTheSweepForever() {
        assertTrue(FileSweepCadence.helloSweepDueFor(storedAtMs = 2_000_000L, inProcessAtMs = 0L, nowMs = 1_000_000L, intervalMs = 300_000L))
    }
}
