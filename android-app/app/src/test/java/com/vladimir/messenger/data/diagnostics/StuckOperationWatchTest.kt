package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.*
import org.junit.Test

class StuckOperationWatchTest {
    @Test fun safeDetailPassesThroughUnchanged() {
        assertEquals("message_received", StuckOperationWatch.coerceDetail("message_received"))
        assertEquals("periodic", StuckOperationWatch.coerceDetail("periodic"))
    }

    @Test fun detailKeepsOnlyASafeAlphabet() {
        assertNull(StuckOperationWatch.coerceDetail(null))
        assertNull(StuckOperationWatch.coerceDetail("   "))
        assertEquals("message_received", StuckOperationWatch.coerceDetail("Message_Received"))
        assertEquals("abcdef", StuckOperationWatch.coerceDetail("ab/cd:ef"))
        assertNull(StuckOperationWatch.coerceDetail("...///:::"))
    }

    @Test fun detailIsTruncatedToAFixedLength() {
        assertEquals("a".repeat(32), StuckOperationWatch.coerceDetail("a".repeat(100)))
    }

    @Test fun trackerKeepsTheOldestInFlightDetail() {
        var now = 1_000L
        val tracker = OperationHealthTracker({ now })
        tracker.begin(DiagnosticOperation.CORE_EVENTS, "message_received")
        now = 2_000L
        tracker.begin(DiagnosticOperation.CORE_EVENTS, "peer_discovered")
        now = 3_000L
        val state = tracker.snapshot().single()
        assertEquals(2, state.inFlight)
        assertEquals(2_000L, state.oldestInFlightMs)
        assertEquals("message_received", state.oldestInFlightDetail)
    }

    @Test fun finishedDetailDoesNotLeakIntoTheSnapshot() {
        var now = 1_000L
        val tracker = OperationHealthTracker({ now })
        val first = tracker.begin(DiagnosticOperation.CORE_EVENTS, "message_received")
        now = 2_000L
        tracker.finish(first, DiagnosticOutcome.OK)
        val state = tracker.snapshot().single()
        assertEquals(0, state.inFlight)
        assertNull(state.oldestInFlightDetail)
    }

    @Test fun stuckThresholdCountsFromTwoMinutes() {
        assertFalse(StuckOperationWatch.isStuck(null))
        assertFalse(StuckOperationWatch.isStuck(119_999L))
        assertTrue(StuckOperationWatch.isStuck(120_000L))
    }

    private fun frame(className: String, method: String) =
        StackTraceElement(className, method, "X.kt", 1)

    @Test fun threadDumpKeepsOnlyOurFramesAndSuspectsFirst() {
        val all = mapOf(
            Thread("foreign-worker") to arrayOf(frame("java.lang.Object", "wait")),
            Thread("apu-ui-health") to arrayOf(frame("com.vladimir.messenger.Foo", "bar")),
            Thread("DefaultDispatcher-worker-1") to arrayOf(
                frame("com.vladimir.messenger.service.CoreServerService", "handleEvent"),
                frame("java.lang.Object", "wait"),
            ),
        )
        val picked = StuckOperationWatch.selectThreads(all)
        assertEquals(2, picked.size)
        assertEquals("DefaultDispatcher-worker-1", picked[0].name)
        // Чужой кадр wait выкинут, остался только наш handleEvent.
        assertEquals(1, picked[0].frames.size)
        assertTrue(picked[0].frames[0].contains("handleEvent"))
        assertEquals("apu-ui-health", picked[1].name)
    }

    @Test fun threadDumpBoundsNamesFramesAndThreadCount() {
        val many = (1..20).associate { index ->
            Thread("apu-$index") to Array(100) { frame("com.vladimir.messenger.Foo", "m$it") }
        }
        val longName = "t".repeat(200)
        val all = many + (Thread(longName) to arrayOf(frame("com.vladimir.messenger.Foo", "bar")))
        val picked = StuckOperationWatch.selectThreads(all)
        assertEquals(8, picked.size)
        for (thread in picked) {
            assertTrue(thread.name.length <= 64)
            assertTrue(thread.frames.size <= 20)
        }
    }

    @Test fun stuckSectionIsAbsentWithoutAStuckOperation() {
        val calm = listOf(
            OperationHealth(DiagnosticOperation.CORE_EVENTS, 1, 0, 0, 5, 5, 0, null, 10L),
        )
        assertNull(StuckOperationWatch.renderSection(calm, emptyList()))
        // Висит, но моложе порога — тоже тихо.
        val young = listOf(
            OperationHealth(
                DiagnosticOperation.CORE_EVENTS, 1, 0, 0, 5, 5, 1, 1_000L, 10L,
                oldestInFlightDetail = "message_received",
            ),
        )
        assertNull(StuckOperationWatch.renderSection(young, emptyList()))
    }

    @Test fun stuckSectionNamesTheOperationDetailAndAge() {
        // Отчёт `сервер1` (2026-11-22): 1162 с на одном обработчике.
        val stuck = listOf(
            OperationHealth(
                DiagnosticOperation.CORE_EVENTS, 1, 0, 0, 5, 5, 1, 1_162_952L, 1_162_952L,
                oldestInFlightDetail = "message_received",
            ),
        )
        val section = StuckOperationWatch.renderSection(stuck, emptyList())
        assertNotNull(section)
        assertTrue(section!!.contains("core_events"))
        assertTrue(section.contains("message_received"))
        assertTrue(section.contains("1162 с"))
        assertTrue(section.contains("дамп потоков недоступен"))
    }

    @Test fun opLineCarriesStuckDetailOnlyWhenSomethingHangs() {
        val hanging = RuntimeHealthSnapshot(
            operations = listOf(
                OperationHealth(
                    DiagnosticOperation.CORE_EVENTS, 1, 0, 0, 5, 5, 1, 1_000L, 10L,
                    oldestInFlightDetail = "peer_discovered",
                ),
            ),
        )
        val calm = RuntimeHealthSnapshot(
            operations = listOf(
                OperationHealth(DiagnosticOperation.CORE_EVENTS, 1, 0, 0, 5, 5, 0, null, 10L),
            ),
        )
        assertTrue(hanging.render().contains("stuck_detail=peer_discovered"))
        assertFalse(calm.render().contains("stuck_detail"))
    }

    @Test fun liveCaptureNeverThrowsAndStaysBounded() {
        val stacks = StuckOperationWatch.captureStacks()
        assertTrue(stacks.size <= StuckOperationWatch.MAX_THREADS)
        for (thread in stacks) {
            assertTrue(thread.name.length <= StuckOperationWatch.MAX_THREAD_NAME)
            assertTrue(thread.frames.size <= StuckOperationWatch.MAX_FRAMES)
        }
    }
}
