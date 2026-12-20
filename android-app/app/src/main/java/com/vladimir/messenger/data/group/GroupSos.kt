package com.vladimir.messenger.data.group

/**
 * Правила красной кнопки SOS в группе.
 *
 * Одно нажатие отправляет сразу несколько тревожных сообщений (от 3 до 5 -
 * настраивается в группе), поэтому повторное нажатие заблокировано не
 * меньше чем на [COOLDOWN_MS]: иначе один взволнованный человек за минуту
 * завалил бы группу десятками тревог, и на сигнал перестали бы реагировать.
 *
 * Кто вправе нажимать - тоже настройка группы: все участники
 * ([PRESS_ALL]), только владелец и администраторы ([PRESS_ADMINS]) или
 * только владелец ([PRESS_OWNER]). Ограниченный (забаненный) участник не
 * нажимает никогда.
 */
object GroupSos {
    const val PRESS_ALL = "ALL"
    const val PRESS_ADMINS = "ADMINS"
    const val PRESS_OWNER = "OWNER"

    /** Варианты «кто может нажимать» в порядке от широкого к узкому. */
    val PRESS_ROLES: List<String> = listOf(PRESS_ALL, PRESS_ADMINS, PRESS_OWNER)

    /** Тревожных сообщений за одно нажатие: минимум и максимум настройки. */
    const val MIN_COUNT = 3
    const val MAX_COUNT = 5
    const val DEFAULT_COUNT = 3

    /** Варианты числа сообщений для кнопок в настройках группы. */
    val COUNT_CHOICES: List<Int> = listOf(3, 4, 5)

    /** Защита от повторного нажатия: не меньше десяти секунд. */
    const val COOLDOWN_MS = 10_000L

    /** Больше знаков в своём тексте тревоги не нужно: сигнал должен читаться целиком. */
    const val MAX_TEXT_CHARS = 200

    /**
     * Текст, который реально уйдёт при нажатии: свой из настроек группы,
     * а если поле пустое - принятый по умолчанию.
     */
    fun effectiveText(custom: String?): String =
        custom?.trim().orEmpty().take(MAX_TEXT_CHARS)
            .ifBlank { com.vladimir.messenger.util.SosMessage.DEFAULT_TEXT }

    fun normalizePressRole(role: String?): String =
        if (role in PRESS_ROLES) role!! else PRESS_ALL

    fun clampCount(count: Int): Int = count.coerceIn(MIN_COUNT, MAX_COUNT)

    /**
     * Вправе ли активный участник нажать SOS. OWNER определяется по текущему
     * ownerId, а не по сохранённой OWNER-метке; неизвестные/неактивные роли
     * не считаются участниками даже при настройке PRESS_ALL.
     */
    fun canPress(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        pressRole: String?,
        isBanned: Boolean,
    ): Boolean {
        if (actorId.isNullOrBlank() || isBanned) return false
        val activeRole = when {
            actorId == groupOwnerId -> GroupRole.OWNER
            actorRole == GroupRole.ADMIN -> GroupRole.ADMIN
            actorRole == GroupRole.MEMBER -> GroupRole.MEMBER
            else -> return false
        }
        return canPress(activeRole, pressRole, isBanned = false)
    }

    /** Pure SOS policy for a role already resolved from current identity/roster state. */
    fun canPress(role: String?, pressRole: String?, isBanned: Boolean): Boolean {
        if (isBanned) return false
        return when (normalizePressRole(pressRole)) {
            PRESS_OWNER -> GroupRole.isOwner(GroupRole.normalize(role))
            PRESS_ADMINS -> GroupRole.isAdminOrOwner(GroupRole.normalize(role))
            else -> true
        }
    }

    /** Сколько ещё ждать до следующего нажатия; 0 - нажимать можно. */
    fun cooldownRemainingMs(lastSentAtMs: Long, nowMs: Long): Long {
        if (lastSentAtMs <= 0L) return 0L
        // Будущая метка (перевод часов, чужая резервная копия) кнопку не запирает.
        if (lastSentAtMs > nowMs) return 0L
        return (COOLDOWN_MS - (nowMs - lastSentAtMs)).coerceAtLeast(0L)
    }
}
