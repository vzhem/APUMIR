package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Имена фоновых задач в отчёте (см. [WorkLoadLabels]).
 *
 * Повод — отчёт `apu-diag/6` от 2026-11-24: `background_cpu_percent=107.9`, а в
 * топе потоков только `WM.task-1..4`. Это пул WorkManager, а не задача, поэтому
 * проверить надо ровно то, что делает виновника называемым: имя класса
 * превращается в короткую метку, а строка отчёта считает сумму и число запусков.
 */
class WorkLoadLabelsTest {

    @Test
    fun `worker suffix and package are dropped`() {
        assertEquals("pushwake", WorkLoadLabels.shortName("com.vladimir.messenger.worker.PushWakeWorker"))
        assertEquals("maintenance", WorkLoadLabels.shortName("MaintenanceWorker"))
        assertEquals("pushwakerecovery", WorkLoadLabels.shortName("worker.PushWakeRecoveryWorker"))
    }

    @Test
    fun `label never comes out empty`() {
        assertEquals("worker", WorkLoadLabels.shortName(""))
        assertEquals("worker", WorkLoadLabels.shortName("Worker"))
        // Метка идёт в отчёт, где печатаются только строчные латинские и цифры.
        assertEquals("a1", WorkLoadLabels.shortName("a1Жук"))
    }

    @Test
    fun `label is bounded`() {
        assertTrue(WorkLoadLabels.shortName("W".repeat(200)).length <= 24)
    }

    @Test
    fun `report line names the heaviest workers first`() {
        val details = listOf(
            OperationDetailHealth(DiagnosticOperation.WORKER, "pushwake", completed = 1453, totalMs = 212_720, maxMs = 30_010),
            OperationDetailHealth(DiagnosticOperation.WORKER, "maintenance", completed = 3, totalMs = 1_200, maxMs = 900),
            // Задача создана, но не запускалась: в строке ей делать нечего.
            OperationDetailHealth(DiagnosticOperation.WORKER, "scheduled", completed = 0, totalMs = 0, maxMs = 0),
        )
        val line = WorkLoadLabels.reportLine(details)
        requireNotNull(line)
        assertTrue("самая тяжёлая задача — первой", line.startsWith("pushwake=212720мс"))
        assertTrue("число запусков и максимум видны", line.contains("maintenance=1200мс (3 раз, макс 900мс)"))
        assertTrue("незапущенной задачи в строке нет", !line.contains("scheduled"))
    }

    @Test
    fun `no measurements means no line`() {
        assertNull(WorkLoadLabels.reportLine(emptyList()))
        assertNull(
            WorkLoadLabels.reportLine(
                listOf(OperationDetailHealth(DiagnosticOperation.WORKER, "pushwake", completed = 0, totalMs = 0, maxMs = 0)),
            ),
        )
    }
}
