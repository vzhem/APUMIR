package com.vladimir.messenger.data.group

/**
 * Задача 84: ранги участников и доступ тем по рангу.
 *
 * Отдельный файл рядом с GroupWire (у него потолок строк): кадры идут тем же
 * конвертом APUGRP1 и перехватываются в GroupRouter до общего разбора, как
 * видеоаватары. Старые версии такой вид не знают и молча пропускают:
 * ранг у них останется 5, тема - открытой, пока не обновятся.
 *
 *   APUGRP1|mrank|groupId|targetNodeId|rank(1..5)
 *   APUGRP1|tgate|groupId|topicId|minRank(1..5)|accessMode(0..2)
 */
internal const val KIND_MEMBER_RANK = "mrank"
internal const val KIND_TOPIC_GATE = "tgate"

internal data class MemberRankFrame(val groupId: String, val targetId: String, val rank: Int)
internal data class TopicGateFrame(val groupId: String, val topicId: String, val minRank: Int, val accessMode: Int)

internal object GroupRankWire {

    fun isPacket(text: String): Boolean =
        text.startsWith("${GroupWire.PREFIX}|$KIND_MEMBER_RANK|") ||
            text.startsWith("${GroupWire.PREFIX}|$KIND_TOPIC_GATE|")

    fun buildMemberRank(groupId: String, targetId: String, rank: Int): String =
        "${GroupWire.PREFIX}|$KIND_MEMBER_RANK|$groupId|$targetId|$rank"

    fun buildTopicGate(groupId: String, topicId: String, minRank: Int, accessMode: Int): String =
        "${GroupWire.PREFIX}|$KIND_TOPIC_GATE|$groupId|$topicId|$minRank|$accessMode"

    fun parseMemberRank(text: String): MemberRankFrame? {
        val p = text.split('|')
        if (p.size != 5 || p[0] != GroupWire.PREFIX || p[1] != KIND_MEMBER_RANK) return null
        if (p[2].isBlank() || p[3].isBlank()) return null
        val rank = p[4].toIntOrNull() ?: return null
        if (rank !in 1..5) return null
        return MemberRankFrame(p[2], p[3], rank)
    }

    fun parseTopicGate(text: String): TopicGateFrame? {
        val p = text.split('|')
        if (p.size != 6 || p[0] != GroupWire.PREFIX || p[1] != KIND_TOPIC_GATE) return null
        if (p[2].isBlank() || p[3].isBlank()) return null
        val minRank = p[4].toIntOrNull() ?: return null
        val mode = p[5].toIntOrNull() ?: return null
        if (minRank !in 1..5 || mode !in 0..2) return null
        return TopicGateFrame(p[2], p[3], minRank, mode)
    }
}
