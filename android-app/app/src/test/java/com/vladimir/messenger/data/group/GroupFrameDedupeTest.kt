package com.vladimir.messenger.data.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Один и тот же групповой кадр не должен разбираться дважды.
 *
 * Отчёт владельца 2026-12-25 14:12 (CUBOT KINGKONG X, v11.74.627, сессия 41 с):
 * `grp_handle=12525 мс (48 раз, макс 4088 мс)` при одном показанном входящем
 * сообщении и `background_cpu_percent_one_core=168,2` — почти вся нагрузка
 * телефона уходила на повторную разборку уже разобранных кадров.
 */
@RunWith(JUnit4::class)
class GroupFrameDedupeTest {

    private fun roster(vararg rows: Pair<String, String>, memberCount: Int = 0) =
        GroupWire.Packet.Roster(
            groupId = "g1",
            entries = rows.map { GroupWire.RosterEntry(it.first, it.second, "MEMBER") },
            memberCount = memberCount,
        )

    @Before
    fun reset() {
        GroupRosterRelayLedger.resetForTest()
    }

    @Test
    fun messageIsKnownByItsOwnIdAndNeverByItsText() {
        // Два одинаковых по тексту сообщения — это два разных сообщения.
        // Владелец требовал, чтобы доходили все; склеивать их нельзя.
        val first = GroupWire.Packet.Message(groupId = "g1", topicId = "", text = "привет", messageId = "m1")
        val second = GroupWire.Packet.Message(groupId = "g1", topicId = "", text = "привет", messageId = "m2")
        assertNotEquals(
            GroupFrameDedupe.key("pk_a", first, "t1"),
            GroupFrameDedupe.key("pk_a", second, "t2"),
        )
    }

    @Test
    fun sameMessageArrivingAgainIsRecognised() {
        val first = GroupWire.Packet.Message(groupId = "g1", topicId = "", text = "привет", messageId = "m1")
        val again = GroupWire.Packet.Message(groupId = "g1", topicId = "", text = "привет", messageId = "m1")
        assertEquals(
            GroupFrameDedupe.key("pk_a", first, "t1"),
            GroupFrameDedupe.key("pk_a", again, "совсем другой транспортный id"),
        )
    }

    @Test
    fun relayedRosterIsRecognisedEvenWithANewTransportId() {
        // Ради этого всё и затевалось: пересобранный состав уходит с новым
        // транспортным id, и прежний ключ его не ловил никогда.
        val one = roster("pk_1" to "Иван", "pk_2" to "Пётр")
        val other = roster("pk_1" to "Иван", "pk_2" to "Пётр")
        assertEquals(
            GroupFrameDedupe.key("pk_a", one, "transport-1"),
            GroupFrameDedupe.key("pk_a", other, "transport-2"),
        )
    }

    @Test
    fun rosterOrderAloneDoesNotDefeatTheMatch() {
        val one = roster("pk_1" to "Иван", "pk_2" to "Пётр")
        val other = roster("pk_2" to "Пётр", "pk_1" to "Иван")
        assertEquals(GroupFrameDedupe.rosterFingerprint(one), GroupFrameDedupe.rosterFingerprint(other))
    }

    @Test
    fun aChangedRosterIsANewFrame() {
        val one = roster("pk_1" to "Иван")
        val other = roster("pk_1" to "Иван", "pk_2" to "Пётр")
        assertNotEquals(GroupFrameDedupe.rosterFingerprint(one), GroupFrameDedupe.rosterFingerprint(other))
    }

    @Test
    fun claimHappensBeforeHandlingSoTwoBrokersCannotBothParse() {
        val reservations = GroupFrameReservations(8)
        assertTrue(reservations.claim("k"))
        // Вторая копия того же кадра, пришедшая с другого брокера, не разбирается.
        assertFalse(reservations.claim("k"))
    }

    @Test
    fun failedHandlingReleasesTheClaimSoTheNextCopyIsProcessed() {
        val reservations = GroupFrameReservations(8)
        assertTrue(reservations.claim("k"))
        reservations.release("k")
        assertTrue(reservations.claim("k"))
    }

    @Test
    fun identicalRosterSnapshotIsRelayedOnlyOnce() {
        assertTrue(GroupRosterRelayLedger.shouldRelay("g1", "abc"))
        // Ровно этот снимок уже уходил — получатели ничего нового не узнают.
        assertFalse(GroupRosterRelayLedger.shouldRelay("g1", "abc"))
        // А изменившийся снимок уходит снова: сходимость состава не ломается.
        assertTrue(GroupRosterRelayLedger.shouldRelay("g1", "def"))
    }

    @Test
    fun differentGroupsDoNotShareTheLedger() {
        assertTrue(GroupRosterRelayLedger.shouldRelay("g1", "abc"))
        assertTrue(GroupRosterRelayLedger.shouldRelay("g2", "abc"))
    }

    @Test
    fun forgettingAGroupLetsItRelayAgain() {
        assertTrue(GroupRosterRelayLedger.shouldRelay("g1", "abc"))
        GroupRosterRelayLedger.forget("g1")
        assertTrue(GroupRosterRelayLedger.shouldRelay("g1", "abc"))
    }
}
