package com.vladimir.messenger.data.file

import java.util.concurrent.ConcurrentHashMap

/**
 * Кого ядро видело в НАШЕЙ локальной сети, а кого — только через интернет.
 *
 * Зачем. Чтобы найти собеседника для прямой передачи файла, телефон сканировал
 * ВСЮ свою подсеть: 254 подключения с таймаутом 300 мс по 24 одновременно.
 * Это занимало около четырёх секунд и повторялось раз в минуту на каждого
 * собеседника — в отчёте владельца 2026-12-25 это видно как `op=file_pump
 * max_ms=4260` и `файлы=8945 мс (19 раз)` за шесть минут. При этом собеседник
 * был в мобильной сети, и LAN не мог найтись НИКОГДА: телефон четыре секунды
 * стучался в 254 чужих адреса впустую.
 *
 * Ядро уже знает ответ: mDNS и прямые соединения с локального адреса приходят
 * событием `peer_discovered` с `is_local = true`, а присутствие через брокер —
 * с `is_local = false`. Здесь эта память и живёт.
 *
 * Правило осторожное: скан подсети выключается ТОЛЬКО когда есть прямое
 * свидетельство, что собеседник бывает лишь через интернет. Если о нём ничего
 * не известно — скан разрешён, как и раньше, чтобы не потерять никого.
 */
internal object LanLocalPeers {

    /** Как давно видели соседа в локальной сети, чтобы считать его «рядом». */
    private const val LOCAL_TTL_MS = 30L * 60_000L

    /** Кого видели в нашей сети (mDNS или прямое соединение с локального адреса). */
    private val localSeenAt = ConcurrentHashMap<String, Long>()

    /** Кого видели ТОЛЬКО через брокер, и ни разу в нашей сети. */
    private val remoteSeenAt = ConcurrentHashMap<String, Long>()

    /** Ядро видело соседа в нашей локальной сети. */
    fun noteLocal(peerId: String, nowMs: Long) {
        if (peerId.isBlank() || nowMs <= 0L) return
        localSeenAt[peerId] = nowMs
        remoteSeenAt.remove(peerId)
    }

    /**
     * Ядро видело соседа через брокер.
     *
     * Не понижает до «только интернет» того, кого уже видели рядом: сосед
     * может быть и там и там, и локальная находка важнее.
     */
    fun noteRemote(peerId: String, nowMs: Long) {
        if (peerId.isBlank() || nowMs <= 0L) return
        if (isKnownLocal(peerId, nowMs)) return
        remoteSeenAt[peerId] = nowMs
    }

    /** Видели ли мы этого соседа в своей локальной сети недавно. */
    fun isKnownLocal(peerId: String, nowMs: Long): Boolean {
        val at = localSeenAt[peerId] ?: return false
        return nowMs - at in 0 until LOCAL_TTL_MS
    }

    /**
     * Стоит ли сканировать подсеть в поисках этого собеседника.
     *
     * `false` — только если ядро видело его исключительно через интернет и ни
     * разу в нашей сети: тогда 254 подключения заведомо пусты. Во всех
     * остальных случаях, включая «ничего не известно», скан разрешён.
     */
    fun shouldScanLocalNetwork(peerId: String, nowMs: Long): Boolean {
        if (peerId.isBlank()) return false
        if (isKnownLocal(peerId, nowMs)) return true
        return !remoteSeenAt.containsKey(peerId)
    }

    /** Только для тестов: забыть всё. */
    internal fun resetForTest() {
        localSeenAt.clear()
        remoteSeenAt.clear()
    }
}
