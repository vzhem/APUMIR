package com.vladimir.messenger.data.file

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Порядок поиска прямого канала: локальная сеть и сигнал через брокеры идут
 * ОДНОВРЕМЕННО, а не один за другим.
 *
 * Владелец 2026-12-25: «чтобы телефоны общались между собой без внешних
 * серверов или хотя бы довести до такого минимального соединения с внешними
 * ресурсами чтобы телефоны максимально стабильно работали сами». Раньше поиск
 * в своей Wi-Fi сети запускался ТОЛЬКО после того, как сигнал через внешние
 * брокеры не удавался, и два телефона в одной комнате шли через интернет.
 */
@RunWith(JUnit4::class)
class LanChannelRaceTest {

    @Test
    fun localSuccessCancelsTheSlowMeshSignal() = runBlocking {
        withTimeout(2_000L) {
            // Сигнал через брокеры «висит» (собеседник не отвечает), а сосед
            // находится в локальной сети сразу. Раньше это стоило бы пяти
            // секунд ожидания сигнала, теперь канал поднимается сразу.
            val signal = async { delay(5_000L); false }
            val local = async { true }
            assertTrue(awaitFirstChannelSuccess(signal, local))
            // Проигравший путь отменён, а не брошен висеть.
            assertTrue(signal.isCancelled)
        }
    }

    @Test
    fun meshSignalStillWinsWhenThePeerIsNotLocal() = runBlocking {
        withTimeout(2_000L) {
            // Сосед не в нашей сети: локальный поиск отвечает «нет», но сигнал
            // через брокеры поднимает канал, как и раньше.
            val signal = async { delay(10L); true }
            val local = async { delay(1L); false }
            assertTrue(awaitFirstChannelSuccess(signal, local))
        }
    }

    @Test
    fun bothPathsFailingIsReportedAsNoChannel() = runBlocking {
        withTimeout(2_000L) {
            val signal = async { false }
            val local = async { false }
            assertFalse(awaitFirstChannelSuccess(signal, local))
        }
    }

    @Test
    fun aFailureOfOnePathDoesNotCancelTheOther() = runBlocking {
        withTimeout(2_000L) {
            // Локальный поиск провалился первым, но сигнал ещё идёт и обязан
            // доработать до конца, а не быть отменённым из-за чужой неудачи.
            val localFailed = CompletableDeferred<Boolean>()
            val signalFinished = CompletableDeferred<Boolean>()
            val signal = async {
                delay(20L)
                signalFinished.complete(true)
                true
            }
            val local = async {
                localFailed.complete(true)
                false
            }
            assertTrue(awaitFirstChannelSuccess(signal, local))
            assertTrue(signalFinished.isCompleted)
        }
    }
}
