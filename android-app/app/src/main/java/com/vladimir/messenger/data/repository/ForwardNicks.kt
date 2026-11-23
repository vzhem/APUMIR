package com.vladimir.messenger.data.repository

/**
 * Ники друзей для «Поделиться в APU»: один запрос всех контактов,
 * карта «узел контакта → @ник». Ник виден второй строкой и участвует
 * в поиске (имя могли поменять, ник — нет).
 *
 * Почему extension: ChatRepository — god-файл, ему расти нельзя.
 */
suspend fun ChatRepository.forwardFriendUsernames(): Map<String, String> =
    runCatching { contactDao.observeAllContactsOnce() }
        .getOrDefault(emptyList())
        .associate { it.id to it.username }
