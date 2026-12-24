package com.vladimir.messenger.data.pet

/**
 * Своё имя питомцу — владелец 2026-12-24: «Питомцу можно ставить имя если у
 * тебя есть третий ранг или выше».
 *
 * Правила живут здесь, а не в экране, потому что имя проверяется в двух местах
 * (диалог ввода и хранилище) и должно проверяться одинаково.
 */
object PetNamePolicy {
    /** Предел длины имени: короткая кличка, а не предложение. */
    const val MAX_NAME_CHARS = 24

    /**
     * Право дать питомцу имя: ранг «Круг друзей» (3) и выше — тот же третий
     * ранг, что открывает фото, голосовые и диктовку
     * ([com.vladimir.messenger.data.rank.RankCapability.PET_NAME]).
     */
    fun canNamePet(qualifiedDirectReferrals: Int): Boolean =
        com.vladimir.messenger.data.rank.FeatureRankPolicy.isAllowed(
            qualifiedDirectReferrals,
            com.vladimir.messenger.data.rank.RankCapability.PET_NAME,
        )

    /**
     * Привести то, что человек написал, к имени: убрать пробелы по краям и
     * лишние внутри, отрезать до [MAX_NAME_CHARS], выбросить управляющие
     * символы. Пустая строка означает «имени нет».
     */
    fun clean(raw: String?): String {
        val withoutControl = raw.orEmpty().filterNot { it.isISOControl() }
        val collapsed = withoutControl.trim().replace(Regex("\\s+"), " ")
        return collapsed.take(MAX_NAME_CHARS).trim()
    }

    /** Годится ли строка в имя: после чистки должно остаться хоть что-то. */
    fun isValid(raw: String?): Boolean = clean(raw).isNotEmpty()

    /** Сколько знаков имени ещё можно набрать. */
    fun remainingChars(current: String): Int =
        (MAX_NAME_CHARS - current.length).coerceAtLeast(0)
}
