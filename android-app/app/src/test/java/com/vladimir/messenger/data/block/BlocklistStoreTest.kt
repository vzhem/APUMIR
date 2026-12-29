package com.vladimir.messenger.data.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Формат файла чёрного списка: пиши — читай без потерь, мусор пропускай.
 * Имя собеседника может содержать что угодно, поэтому чистится при записи,
 * а разделители формата в файл не попадают никогда.
 */
class BlocklistStoreTest {

    @Test
    fun roundTripPreservesEntries() {
        val entries = listOf(
            BlocklistEntry("pk_abcdef12", "Аня", 100L),
            BlocklistEntry("pk_1234567", "Борис Б.", 200L),
        )
        assertEquals(entries, parseBlocklist(serializeBlocklist(entries)))
    }

    @Test
    fun emptySerializesToEmptyAndBack() {
        assertEquals("", serializeBlocklist(emptyList()))
        assertTrue(parseBlocklist("").isEmpty())
        assertTrue(parseBlocklist("   \n  ").isEmpty())
    }

    @Test
    fun cleanNameRemovesDelimiters() {
        assertEquals("а б в", cleanBlocklistName("а|б\nв"))
        assertEquals("имя", cleanBlocklistName("  имя  "))
        assertEquals("", cleanBlocklistName(""))
    }

    @Test
    fun garbageLinesAreSkipped() {
        val raw = listOf(
            "pk_abcdef12|100|Аня",
            "без разделителей",
            "pk_1234567|не число|Борис",
            "|300|пустой id",
            "pk_abcdef12|400|дубль",
            "",
        ).joinToString("\n")
        val parsed = parseBlocklist(raw)
        assertEquals(1, parsed.size)
        assertEquals("pk_abcdef12", parsed[0].nodeId)
        assertEquals("Аня", parsed[0].displayName)
        assertEquals(100L, parsed[0].blockedAtMs)
    }

    @Test
    fun canonicalLowercasesPkIds() {
        assertEquals("pk_abcdef12", canonicalBlocklistId("pk_ABCDEF12"))
        assertEquals("pk_abcdef12", canonicalBlocklistId("  PK_ABCDEF12 "))
    }

    @Test
    fun canonicalKeepsNonPkIdsTrimmed() {
        assertEquals("legacy-id", canonicalBlocklistId(" legacy-id "))
        assertEquals("", canonicalBlocklistId("   "))
    }

    @Test
    fun nameWithPipeSurvivesViaCleaning() {
        // Имя с разделителем чистится до записи — файл остаётся читаемым.
        val entry = BlocklistEntry("pk_abcdef12", cleanBlocklistName("а|б"), 5L)
        val parsed = parseBlocklist(serializeBlocklist(listOf(entry)))
        assertEquals(listOf(entry), parsed)
    }
}
