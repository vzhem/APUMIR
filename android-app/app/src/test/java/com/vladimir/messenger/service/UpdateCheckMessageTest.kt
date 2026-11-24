package com.vladimir.messenger.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Тост после «Проверить новую версию» не должен обещать больше, чем проверено.
 * Владелец 2026-11-23: на телефоне с ПОСЛЕДНЕЙ версией (v11.74.563) тост
 * говорил «соседей в сети нет», хотя соседей было 5, а ответ дал сайт.
 */
class UpdateCheckMessageTest {

    @Test
    fun `confirmed up to date is not reported as a network problem`() {
        assertEquals(
            UpdateCheckMessage.UpToDate,
            updateCheckMessage(releaseFound = false, neighborOffers = 0, outcome = "up_to_date"),
        )
    }

    @Test
    fun `up to date beats the empty swarm`() {
        // Соседей спросили (asked>0), но предложений нет - это не повод врать
        // про сеть: канал ответил, версия последняя.
        assertEquals(
            UpdateCheckMessage.UpToDate,
            updateCheckMessage(releaseFound = false, neighborOffers = 0, outcome = "up_to_date"),
        )
    }

    @Test
    fun `deferred or incomplete checks are never called no updates`() {
        listOf(
            "network_error",
            "http_error",
            "invalid_response",
            "unavailable",
            "asset_missing",
            "fallback_not_due",
            "swarm_first_no_http",
            "swarm_search_pending",
            "",
            "never_checked",
        ).forEach { outcome ->
            assertEquals(
                "outcome=$outcome",
                UpdateCheckMessage.Unreachable,
                updateCheckMessage(releaseFound = false, neighborOffers = 0, outcome = outcome),
            )
        }
    }

    @Test
    fun `official release wins over neighbour cards`() {
        assertEquals(
            UpdateCheckMessage.FoundOfficialAndPeers,
            updateCheckMessage(releaseFound = true, neighborOffers = 2, outcome = "update_available"),
        )
        assertEquals(
            UpdateCheckMessage.FoundOfficial,
            updateCheckMessage(releaseFound = true, neighborOffers = 0, outcome = "update_available"),
        )
        assertEquals(
            UpdateCheckMessage.FoundPeers,
            updateCheckMessage(releaseFound = false, neighborOffers = 1, outcome = "unavailable"),
        )
    }
}
