package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.*
import org.junit.Test

class RuntimeHealthTest {
    @Test fun tracksSuccessFailureCancellationAndInFlightAge() {
        var now = 100L
        val tracker = OperationHealthTracker({ now })
        val ok = tracker.begin(DiagnosticOperation.CORE_EVENTS)
        now = 125
        tracker.finish(ok, DiagnosticOutcome.OK)
        val fail = tracker.begin(DiagnosticOperation.CORE_EVENTS)
        now = 165
        tracker.finish(fail, DiagnosticOutcome.FAILED)
        val cancel = tracker.begin(DiagnosticOperation.CORE_EVENTS)
        now = 170
        tracker.finish(cancel, DiagnosticOutcome.CANCELLED)
        tracker.begin(DiagnosticOperation.CORE_EVENTS)
        now = 200
        val state = tracker.snapshot().single()
        assertEquals(3L, state.completed)
        assertEquals(1L, state.failed)
        assertEquals(1L, state.cancelled)
        assertEquals(70L, state.totalMs)
        assertEquals(5L, state.lastMs)
        assertEquals(40L, state.maxMs)
        assertEquals(1, state.inFlight)
        assertEquals(30L, state.oldestInFlightMs)
        assertEquals(30L, state.lastFinishedAgoMs)
    }

    @Test fun doubleFinishAndForeignTicketsCannotFinishAnotherOperation() {
        val tracker = OperationHealthTracker({ 0L })
        val other = OperationHealthTracker({ 0L })
        val own = tracker.begin(DiagnosticOperation.APK_PUMP)
        tracker.finish(other.begin(DiagnosticOperation.APK_PUMP), DiagnosticOutcome.FAILED)
        assertEquals(1, tracker.snapshot().single().inFlight)
        tracker.finish(own, DiagnosticOutcome.OK)
        tracker.finish(own, DiagnosticOutcome.FAILED)
        assertEquals(1L, tracker.snapshot().single().completed)
        assertEquals(0L, tracker.snapshot().single().failed)
    }

    @Test fun activeTimingsAreBoundedAndRecoveredWhenFinished() {
        val tracker = OperationHealthTracker({ 0L })
        val tickets = (1..32).map { tracker.begin(DiagnosticOperation.FILE_PUMP) }
        assertTrue(tickets.all { it != null })
        assertNull(tracker.begin(DiagnosticOperation.FILE_PUMP))
        assertEquals(1L, tracker.dropped)
        tickets.forEach { tracker.finish(it, DiagnosticOutcome.OK) }
        assertNotNull(tracker.begin(DiagnosticOperation.FILE_PUMP))
        assertEquals(32L, tracker.snapshot().single().completed)
    }

    @Test fun durationsCannotBecomeNegative() {
        var now = 100L
        val tracker = OperationHealthTracker({ now })
        val ticket = tracker.begin(DiagnosticOperation.FILE_PUMP)
        now = 50
        tracker.finish(ticket, DiagnosticOutcome.OK)
        assertEquals(0L, tracker.snapshot().single().lastMs)
        now = 0
        assertEquals(0L, tracker.snapshot().single().lastFinishedAgoMs)
    }

    @Test fun aKnownWaitIsRecordedFromItsOwnNumberAndNeverCalledAPause() {
        // Очередь к мьютексу насоса файлов: 4 минуты ожидания при нулевом CPU.
        // Это НЕ пауза процесса и НЕ работа — ровно число, которое передали.
        var now = 1_000L
        val tracker = OperationHealthTracker({ now }, { 0L })
        val ticket = tracker.begin(DiagnosticOperation.FILE_PUMP_WAIT)!!
        now = 241_000L
        tracker.finish(ticket, DiagnosticOutcome.OK, durationMs = 240_000L)
        val wait = tracker.snapshot().single()
        assertEquals(DiagnosticOperation.FILE_PUMP_WAIT, wait.operation)
        assertEquals(240_000L, wait.totalMs)
        assertEquals(240_000L, wait.maxMs)
        assertEquals(0L, wait.paused)
        assertEquals(0, wait.inFlight)
    }

    @Test fun theReportSeparatesFileWorkFromWaitingForTheQueue() {
        // Отчёт `сервер7` (2026-11-22): `файлы` 69 889 411 мс при стоящих
        // передачах. Число верное, но это сумма вместе с ожиданием очереди —
        // отчёт обязан назвать работу отдельно.
        val pump = OperationHealth(
            operation = DiagnosticOperation.FILE_PUMP, completed = 10, failed = 0, cancelled = 0,
            lastMs = 1_000, maxMs = 30_000, inFlight = 0, oldestInFlightMs = null,
            lastFinishedAgoMs = 100, totalMs = 69_889_411,
        )
        val waiting = OperationHealth(
            operation = DiagnosticOperation.FILE_PUMP_WAIT, completed = 10, failed = 0, cancelled = 0,
            lastMs = 1_000, maxMs = 60_000, inFlight = 0, oldestInFlightMs = null,
            lastFinishedAgoMs = 100, totalMs = 60_000_000,
        )
        val rendered = RuntimeHealthSnapshot(operations = listOf(pump, waiting)).render()
        assertTrue(rendered, rendered.contains("файлы: сумма=69889411мс · ожидание_очереди=60000000мс · работа=9889411мс"))
        assertTrue(rendered.contains("file_pump_wait — время ОЖИДАНИЯ"))
    }

    @Test fun frozenProcessIsReportedAsPauseNotAsWork() {
        // Отчёт сервер21 (2026-11-22): op=core_events · max_ms=2819954 — 47 минут
        // «в одном событии». Это была заморозка процесса: время шло, CPU нет.
        var wall = 1_000L
        var cpu = 500L
        val tracker = OperationHealthTracker({ wall }, { cpu })
        val ticket = tracker.begin(DiagnosticOperation.CORE_EVENTS)
        wall += 2_819_954L
        cpu += 40L
        tracker.finish(ticket, DiagnosticOutcome.OK)
        val state = tracker.snapshot().single()
        assertEquals(1L, state.paused)
        assertEquals(2_819_954L, state.pausedMaxMs)
        // Работа — это потраченный CPU, а не ноль: обработчик работал 40 мс,
        // и max_ms обязан остаться полезным для этого измерения.
        assertEquals(40L, state.maxMs)
        assertEquals(40L, state.lastMs)
        assertEquals(40L, state.totalMs)
    }

    @Test fun aLongHandlerThatBurnedCpuStaysVisibleAsItsOwnMax() {
        // Горячий цикл того же размера — настоящий дефект, и спрятать его нельзя.
        var wall = 1_000L
        var cpu = 500L
        val tracker = OperationHealthTracker({ wall }, { cpu })
        val ticket = tracker.begin(DiagnosticOperation.CORE_EVENTS)
        wall += 200_000L
        cpu += 190_000L
        tracker.finish(ticket, DiagnosticOutcome.OK)
        val state = tracker.snapshot().single()
        assertEquals(0L, state.paused)
        assertEquals(200_000L, state.maxMs)
    }

    @Test fun unknownCpuCounterNeverInventsAPause() {
        val tracker = OperationHealthTracker({ 0L }, { 0L })
        val ticket = tracker.begin(DiagnosticOperation.CORE_EVENTS)
        assertEquals(0L, tracker.snapshot().single().paused)
        tracker.finish(ticket, DiagnosticOutcome.OK)
        assertEquals(0L, tracker.snapshot().single().paused)
    }

    @Test fun coreEventBreakdownNamesTheExpensiveEventType() {
        // Отчёт CUBOT KINGKONG 9 (2026-11-23): `события_ядра` 26 927 кругов и
        // 3 052 285 мс, а виновника по числу не видно. Разбивка по типу
        // события называет его: каждый круг `message_received` стоил 100 мс,
        // `peer_discovered` — 5 мс.
        var now = 0L
        val tracker = OperationHealthTracker({ now })
        repeat(3) {
            val ticket = tracker.begin(DiagnosticOperation.CORE_EVENTS, "message_received")
            now += 100
            tracker.finish(ticket, DiagnosticOutcome.OK)
        }
        repeat(4) {
            val ticket = tracker.begin(DiagnosticOperation.CORE_EVENTS, "peer_discovered")
            now += 5
            tracker.finish(ticket, DiagnosticOutcome.OK)
        }
        // Ожидание очереди файлов — своя операция: её разбивка отдельная и не
        // подмешивается в «события ядра».
        val wait = tracker.begin(DiagnosticOperation.FILE_PUMP_WAIT, "periodic")
        now += 900
        tracker.finish(wait, DiagnosticOutcome.OK, durationMs = 900)

        val breakdown = tracker.detailSnapshot(DiagnosticOperation.CORE_EVENTS)
        assertEquals(2, breakdown.size)
        assertEquals("message_received", breakdown[0].detail)
        assertEquals(3L, breakdown[0].completed)
        assertEquals(300L, breakdown[0].totalMs)
        assertEquals(100L, breakdown[0].maxMs)
        assertEquals("peer_discovered", breakdown[1].detail)
        assertEquals(20L, breakdown[1].totalMs)
        val waitBreakdown = tracker.detailSnapshot(DiagnosticOperation.FILE_PUMP_WAIT)
        assertEquals(1, waitBreakdown.size)
        assertEquals("periodic", waitBreakdown[0].detail)
        assertEquals(900L, waitBreakdown[0].totalMs)
        // Потолок: метки сверх лимита не растят память, но и не прячутся молча.
        assertEquals(0L, tracker.droppedDetails)
    }

    @Test fun coreEventBreakdownIsBoundedAndCountsWhatItDropped() {
        val tracker = OperationHealthTracker({ 0L })
        val first = tracker.begin(DiagnosticOperation.CORE_EVENTS, "event_0")
        tracker.finish(first, DiagnosticOutcome.OK)
        repeat(200) { index ->
            val ticket = tracker.begin(DiagnosticOperation.CORE_EVENTS, "event_$index")
            tracker.finish(ticket, DiagnosticOutcome.OK)
        }
        assertEquals(64, tracker.detailSnapshot(DiagnosticOperation.CORE_EVENTS, limit = 100).size)
        assertTrue(tracker.droppedDetails > 0L)
    }

    @Test fun backgroundCreatesNoProbeAndOnlyOneCanBeOutstanding() {
        val tracker = UiResponsivenessTracker()
        assertNull(tracker.begin(0))
        tracker.visible(true)
        assertNotNull(tracker.begin(0))
        repeat(100) { assertNull(tracker.begin(1000)) }
        assertEquals(0L, tracker.snapshot(1000).samples)
        assertEquals(1000L, tracker.snapshot(1000).pendingAgeMs)
    }

    @Test fun overdueIsCountedOnceAndCompletionIsNotDoubleCounted() {
        val tracker = UiResponsivenessTracker()
        tracker.visible(true)
        val id = tracker.begin(100)!!
        assertNull(tracker.checkOverdue(1599))
        assertEquals(1500L, tracker.checkOverdue(1600))
        assertNull(tracker.checkOverdue(5000))
        tracker.complete(id, 5100)
        tracker.complete(id, 6100)
        val state = tracker.snapshot(6200)
        assertEquals(1L, state.samples)
        assertEquals(1L, state.lateCompleted)
        assertEquals(1L, state.overdueProbes)
        assertEquals(5000L, state.maxCompletedLagMs)
        assertNull(state.pendingAgeMs)
    }

    @Test fun screenOffOrStopDiscardsOldProbeWithoutCallingItAnAnr() {
        val tracker = UiResponsivenessTracker()
        tracker.visible(true)
        val stale = tracker.begin(100)!!
        tracker.visible(false)
        assertNull(tracker.checkOverdue(100_000))
        tracker.complete(stale, 100_000)
        tracker.visible(true)
        val fresh = tracker.begin(100_000)!!
        tracker.complete(stale, 100_001)
        assertEquals(0L, tracker.snapshot(100_001).samples)
        tracker.complete(fresh, 100_002)
        assertEquals(1L, tracker.snapshot(100_002).samples)
        assertEquals(2L, tracker.snapshot(100_002).maxCompletedLagMs)
        assertEquals(0L, tracker.snapshot(100_002).overdueProbes)
    }

    @Test fun repeatedVisibleDoesNotDiscardARealStall() {
        val tracker = UiResponsivenessTracker()
        tracker.visible(true)
        tracker.begin(10)
        tracker.visible(true)
        assertEquals(1500L, tracker.checkOverdue(1510))
    }

    @Test fun androidExitReasonsUseFixedLabelsAndUnknownCodesDoNotLeakRawValues() {
        val expected = listOf(
            ProcessExitReason.UNKNOWN, ProcessExitReason.EXIT_SELF, ProcessExitReason.SIGNALED,
            ProcessExitReason.LOW_MEMORY, ProcessExitReason.CRASH, ProcessExitReason.NATIVE_CRASH,
            ProcessExitReason.ANR, ProcessExitReason.INITIALIZATION_FAILURE, ProcessExitReason.PERMISSION_CHANGE,
            ProcessExitReason.EXCESSIVE_RESOURCE_USAGE, ProcessExitReason.USER_REQUESTED, ProcessExitReason.USER_STOPPED,
            ProcessExitReason.DEPENDENCY_DIED, ProcessExitReason.OTHER, ProcessExitReason.FREEZER,
            ProcessExitReason.PACKAGE_STATE_CHANGE, ProcessExitReason.PACKAGE_UPDATED,
        )
        expected.forEachIndexed { code, reason -> assertEquals(reason, ProcessExitReason.fromAndroidReason(code)) }
        assertEquals(ProcessExitReason.OTHER, ProcessExitReason.fromAndroidReason(-1))
        assertEquals(ProcessExitReason.OTHER, ProcessExitReason.fromAndroidReason(9_999))
        val report = RuntimeHealthSnapshot(
            exitHistory = listOf(PreviousProcessExit(ProcessExitReason.fromAndroidReason(2), 100, 100)),
            exitStatus = ExitHistoryStatus.READY,
        ).render()
        assertTrue(report.contains("reason=signaled"))
        assertFalse(report.contains("reason=2"))
    }

    @Test fun reportExportsOnlyEnumsCountsAndAtMostThreeExitReasons() {
        val report = RuntimeHealthSnapshot(
            operations = listOf(OperationHealth(DiagnosticOperation.KEY_MODE_PROBE, 0, 0, 0, 0, 0, 1, 12_000, null)),
            exitHistory = List(6) { PreviousProcessExit(ProcessExitReason.ANR, 1000, 100) },
            exitStatus = ExitHistoryStatus.READY,
        ).render()
        assertTrue(report.contains("op=key_mode_probe"))
        assertTrue(report.contains("oldest_in_flight_ms=12000"))
        assertEquals(3, Regex("reason=anr").findAll(report).count())
        assertTrue(report.contains("не является доказательством ANR"))
        assertTrue(report.contains("не подтверждает доставку"))
        assertFalse(report.contains("reason=6"))
    }
}
