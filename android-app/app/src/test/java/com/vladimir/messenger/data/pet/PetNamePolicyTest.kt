package com.vladimir.messenger.data.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Своё имя питомцу — с третьего ранга (владелец 2026-12-24: «Питомцу можно
 * ставить имя если у тебя есть третий ранг или выше»).
 */
class PetNamePolicyTest {

    @Test
    fun namingOpensFromTheThirdRank() {
        assertFalse(PetNamePolicy.canNamePet(0))
        assertFalse(PetNamePolicy.canNamePet(1))
        assertFalse(PetNamePolicy.canNamePet(2))
        assertTrue(PetNamePolicy.canNamePet(3))
        assertTrue(PetNamePolicy.canNamePet(10))
        assertTrue(PetNamePolicy.canNamePet(1000))
    }

    @Test
    fun nameIsTrimmedCollapsedAndShortened() {
        assertEquals("Барсик", PetNamePolicy.clean("  Барсик  "))
        assertEquals("Рыжий Кот", PetNamePolicy.clean("Рыжий   Кот"))
        assertEquals("", PetNamePolicy.clean("   "))
        assertEquals("", PetNamePolicy.clean(null))
        assertEquals("", PetNamePolicy.clean("\n\t"))
        // Управляющие символы в имя не попадают.
        assertEquals("Мурзик", PetNamePolicy.clean("Мур\u0000зик"))
        // Слишком длинное имя обрезается до предела.
        val long = "а".repeat(PetNamePolicy.MAX_NAME_CHARS + 10)
        assertEquals(PetNamePolicy.MAX_NAME_CHARS, PetNamePolicy.clean(long).length)
    }

    @Test
    fun validityFollowsTheCleanedName() {
        assertTrue(PetNamePolicy.isValid("Барсик"))
        assertFalse(PetNamePolicy.isValid(" "))
        assertFalse(PetNamePolicy.isValid(null))
        assertEquals(0, PetNamePolicy.remainingChars("а".repeat(PetNamePolicy.MAX_NAME_CHARS + 5)))
        assertEquals(PetNamePolicy.MAX_NAME_CHARS - 3, PetNamePolicy.remainingChars("Бар"))
    }
}
