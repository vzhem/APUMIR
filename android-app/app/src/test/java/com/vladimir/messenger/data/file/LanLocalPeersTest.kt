package com.vladimir.messenger.data.file

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Когда сканировать подсеть в поисках собеседника, а когда это заведомо пусто.
 *
 * Отчёт владельца 2026-12-25: `op=file_pump max_ms=4260`, `файлы=8945 мс
 * (19 раз)` за шесть минут — телефон сканировал все 254 адреса своей подсети
 * раз в минуту на собеседника, который был в мобильной сети и в LAN не
 * находился никогда.
 */
@RunWith(JUnit4::class)
class LanLocalPeersTest {

    @Before
    fun reset() {
        LanLocalPeers.resetForTest()
    }

    @Test
    fun unknownPeerIsStillScannedSoNobodyIsLost() {
        // О собеседнике ничего не известно — скан разрешён, как и раньше.
        assertTrue(LanLocalPeers.shouldScanLocalNetwork("pk_unknown", 1_000L))
    }

    @Test
    fun peerSeenOnlyViaBrokerIsNotWorthScanningFor() {
        // Ядро видело его только через интернет: 254 подключения заведомо пусты.
        LanLocalPeers.noteRemote("pk_remote", 1_000L)
        assertFalse(LanLocalPeers.shouldScanLocalNetwork("pk_remote", 1_100L))
    }

    @Test
    fun peerSeenOnOurWifiIsScannedFor() {
        LanLocalPeers.noteLocal("pk_near", 1_000L)
        assertTrue(LanLocalPeers.isKnownLocal("pk_near", 1_100L))
        assertTrue(LanLocalPeers.shouldScanLocalNetwork("pk_near", 1_100L))
    }

    @Test
    fun localSightingWinsOverRemoteOne() {
        // Сосед может быть и в нашей сети, и через брокер: локальная находка
        // важнее, иначе прямой канал перестал бы искаться у соседа в той же Wi-Fi.
        LanLocalPeers.noteLocal("pk_both", 1_000L)
        LanLocalPeers.noteRemote("pk_both", 1_100L)
        assertTrue(LanLocalPeers.shouldScanLocalNetwork("pk_both", 1_200L))
    }

    @Test
    fun comingToOurWifiReopensTheScan() {
        // Был только через интернет, потом пришёл в нашу сеть — скан снова нужен.
        LanLocalPeers.noteRemote("pk_guest", 1_000L)
        assertFalse(LanLocalPeers.shouldScanLocalNetwork("pk_guest", 1_100L))
        LanLocalPeers.noteLocal("pk_guest", 2_000L)
        assertTrue(LanLocalPeers.shouldScanLocalNetwork("pk_guest", 2_100L))
    }

    @Test
    fun staleLocalSightingExpiresInsteadOfBlockingForever() {
        LanLocalPeers.noteLocal("pk_old", 1_000L)
        // Пока находка свежая — сосед считается «рядом», скан разрешён.
        val soon = 1_000L + 10L * 60_000L
        assertTrue(LanLocalPeers.isKnownLocal("pk_old", soon))
        // Через полчаса находка устарела — считаем, что ничего не известно,
        // и снова разрешаем скан, а не запрещаем навсегда.
        val muchLater = 1_000L + 31L * 60_000L
        assertFalse(LanLocalPeers.isKnownLocal("pk_old", muchLater))
        assertTrue(LanLocalPeers.shouldScanLocalNetwork("pk_old", muchLater))
    }

    @Test
    fun blankPeerIdNeverScans() {
        assertFalse(LanLocalPeers.shouldScanLocalNetwork("", 1_000L))
    }
}
