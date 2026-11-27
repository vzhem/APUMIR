package com.vladimir.messenger.data.settings

/**
 * Видимость раздела «Настройка IPv6» и работа IPv6-прокси.
 *
 * Владелец 2026-11-25: «давай пока скроем из настроек пользование IPv6, так как
 * пока нет таких пользователей».
 *
 * Выключатель, а не удаление кода: разбор реквизитов прокси, проверка живости,
 * восстановление HTTP-моста, автопилот и проброс через ядро остаются на месте и
 * возвращаются одним значением, когда появятся такие пользователи.
 *
 * В отличие от прокси-туннеля из [ProxyFeature], здесь скрыт только раздел
 * настроек: пока [AVAILABLE] выключен, сохранённые реквизиты не активируются
 * (`Ipv6NetworkSettings.readFromPrefs` читает `enabled` как false), поэтому
 * телефон с обновлением не остаётся в чужом туннеле, о котором уже нельзя
 * узнать из интерфейса и нельзя выключить.
 */
object Ipv6Feature {
    /** Показывать ли раздел IPv6 в настройках и применять ли IPv6-прокси. */
    const val AVAILABLE: Boolean = false

    /** Only controls the direct-transport switch in the network dialog; it does not change IPv6 routing. */
    const val SHOW_DIRECT_TRANSPORT_SWITCH: Boolean = false
}
