package com.vladimir.messenger.data.group

/**
 * Тематический кусок [GroupWire] (виды пакетов тем, их сборка), вынесенный
 * рядом из-за потолка строк god-файла. Разбор темы остался в GroupWire.parse
 * и ссылается на эти константы из того же пакета.
 */
internal const val KIND_TOPIC = "topic"

// Раунд 260: переименование/смена значка темы. Старые версии молча
// пропускают неизвестный вид - обновление дойдёт после автоапдейта.
internal const val KIND_TOPIC_UPDATED = "topicup"

// Задача 73: удаление темы (не служебной General) со всеми сообщениями.
internal const val KIND_TOPIC_DELETED = "topicdel"

internal fun buildTopicCreated(
    groupId: String,
    topicId: String,
    name: String,
    iconEmoji: String = "",
): String =
    "${GroupWire.PREFIX}|$KIND_TOPIC|$groupId|$topicId|${GroupWire.encode(name)}" +
        if (iconEmoji.isNotEmpty()) "|${GroupWire.encode(iconEmoji)}" else ""

/** Раунд 260: тема переименована и/или сменила значок. */
internal fun buildTopicUpdated(
    groupId: String,
    topicId: String,
    name: String,
    iconEmoji: String,
): String =
    "${GroupWire.PREFIX}|$KIND_TOPIC_UPDATED|$groupId|$topicId|${GroupWire.encode(name)}|${GroupWire.encode(iconEmoji)}"

/** Задача 73: тема удалена; участники убирают её локально тем же действием. */
internal fun buildTopicDeleted(groupId: String, topicId: String): String =
    "${GroupWire.PREFIX}|$KIND_TOPIC_DELETED|$groupId|$topicId"
