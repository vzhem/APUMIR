package com.vladimir.messenger.data.group

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Опознание повторно пришедшего группового кадра.
 *
 * Зачем отдельно и почему именно так.
 *
 * Отчёт владельца 2026-12-25 14:12 (CUBOT KINGKONG X, v11.74.627, сессия 41 с):
 * `grp_handle=12525 мс (48 раз, макс 4088 мс)` при ОДНОМ показанном входящем
 * сообщении, `события_ядра=39639 мс (696 раз)` и `background_cpu_percent_one_core
 * =168,2`. То есть почти всю нагрузку телефона давали не сообщения, а повторная
 * разборка одних и тех же групповых кадров.
 *
 * Прежняя защита от повторов имела два изъяна, и оба видны в коде.
 *
 * 1. Ключ запоминался ПОСЛЕ разбора: `groupPacketProcessed(handle, remember)`
 *    делал `handle()`, и только потом `remember()`. Пока первый экземпляр
 *    кадра разбирался (в этом отчёте — до 4 088 мс), второй экземпляр того же
 *    кадра успевал пройти проверку и разбирался заново. Телефон держит два
 *    брокера, и один и тот же кадр приходит с обоих.
 *
 * 2. У `GroupWire.Packet.Roster` нет идентификатора в конверте, поэтому
 *    ключом служил транспортный id. Но состав группы ПЕРЕСЫЛАЕТСЯ дальше
 *    (`GroupRepository.relayRoster`), а пересобранный кадр уходит с НОВЫМ
 *    транспортным id. Вернувшись, он не совпадал ни с одним прежним ключом и
 *    разбирался как новый — и порождал следующую пересылку.
 *
 * Правило для сообщений НЕ меняется: сообщение опознаётся только по своему id.
 * Два одинаковых по тексту сообщения — это два разных сообщения, и владелец
 * отдельно требовал, чтобы доходили все; склеивать их по тексту нельзя.
 */
internal object GroupFrameDedupe {

    /**
     * Ключ кадра: у сообщения — его собственный id, у состава группы — отпечаток
     * содержимого (он не зависит от того, через сколько рук кадр пришёл), у
     * остального — транспортный id, как и раньше.
     */
    fun key(senderId: String, packet: GroupWire.Packet, transportMessageId: String): String {
        val envelopeId = (packet as? GroupWire.Packet.Message)?.messageId.orEmpty()
        if (envelopeId.isNotBlank()) return "$senderId|$envelopeId"
        if (packet is GroupWire.Packet.Roster) return "$senderId|roster|${rosterFingerprint(packet)}"
        return "$senderId|$transportMessageId"
    }

    /**
     * Отпечаток состава: одна и та же группа участников даёт один и тот же
     * отпечаток, независимо от порядка строк и от того, кто переслал кадр.
     */
    fun rosterFingerprint(packet: GroupWire.Packet.Roster): String {
        val rows = packet.entries
            .map { "${it.nodeId}\u0001${it.displayName}\u0001${it.role}\u0001${it.adminMask ?: ""}" }
            .sorted()
            .joinToString("\u0002")
        return sha16("${packet.groupId}\u0003${packet.memberCount}\u0003$rows")
    }

    /** Короткий отпечаток содержимого; 16 шестнадцатеричных знаков достаточно. */
    fun sha16(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val builder = StringBuilder(16)
        for (index in 0 until 8) {
            val byte = digest[index].toInt() and 0xFF
            builder.append(HEX[byte ushr 4]).append(HEX[byte and 0x0F])
        }
        return builder.toString()
    }

    private const val HEX = "0123456789abcdef"
}

/**
 * Бронь ключа ДО разбора, а не после.
 *
 * Кадр занимает ключ сразу, поэтому второй экземпляр того же кадра, пришедший
 * с другого брокера в ту же миллисекунду, разбираться не начинает. Если разбор
 * упал или был отменён, бронь снимается — иначе кадр, который не удалось
 * обработать один раз, не удалось бы обработать уже никогда.
 */
internal class GroupFrameReservations(private val maxKeys: Int) {

    private val keys = object : LinkedHashMap<String, Unit>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>): Boolean =
            size > maxKeys
    }

    /** true — ключ наш, разбираем; false — такой кадр уже разбирали или разбирают. */
    fun claim(key: String): Boolean = synchronized(keys) {
        if (keys.containsKey(key)) return false
        keys[key] = Unit
        true
    }

    /** Разбор не удался: снять бронь, чтобы следующая копия кадра дошла. */
    fun release(key: String) {
        synchronized(keys) { keys.remove(key) }
    }
}

/**
 * Что мы уже рассылали по составу каждой группы.
 *
 * `applyRoster` пересылает объединённый список участников всем участникам,
 * когда состав изменился. Это сходится само по себе, но только пока каждая
 * пересылка действительно несёт что-то новое. Если разосланный снимок совпал
 * с предыдущим, слать его снова нечего: получатели ничего не узнают, а телефон
 * потратит и сеть, и батарею.
 */
internal object GroupRosterRelayLedger {

    private const val MAX_TRACKED_GROUPS = 256

    private val lastRelayed = ConcurrentHashMap<String, String>()

    /** true — этот снимок состава рассылать стоит; false — мы его уже рассылали. */
    fun shouldRelay(groupId: String, fingerprint: String): Boolean {
        if (groupId.isBlank()) return false
        if (lastRelayed[groupId] == fingerprint) return false
        if (lastRelayed.size >= MAX_TRACKED_GROUPS) lastRelayed.clear()
        lastRelayed[groupId] = fingerprint
        return true
    }

    /** Группу покинули или удалили — помнить нечего. */
    fun forget(groupId: String) {
        lastRelayed.remove(groupId)
    }

    /** Только для тестов. */
    internal fun resetForTest() {
        lastRelayed.clear()
    }
}
