package com.fcyber.chat.feature.onboarding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StringsTest {
    @Test
    fun `en and es cover exactly the same keys`() {
        assertEquals(OnboardingKey.entries.toSet(), OnboardingStrings.en.keys)
        assertEquals(OnboardingKey.entries.toSet(), OnboardingStrings.es.keys)
    }

    @Test
    fun `no value is blank in either language`() {
        for (v in OnboardingStrings.en.values) assertFalse(v.isBlank())
        for (v in OnboardingStrings.es.values) assertFalse(v.isBlank())
    }

    @Test
    fun `es has at least one accented or special character somewhere`() {
        val accented = "áéíóúñÁÉÍÓÚÑ¿¡"
        assertTrue(OnboardingStrings.es.values.any { v -> v.any { it in accented } })
    }

    @Test
    fun `t falls back to english for an unknown language code`() {
        assertEquals(OnboardingStrings.en[OnboardingKey.WELCOME_TITLE], OnboardingStrings.t("fr", OnboardingKey.WELCOME_TITLE))
        assertEquals(OnboardingStrings.es[OnboardingKey.WELCOME_TITLE], OnboardingStrings.t("es", OnboardingKey.WELCOME_TITLE))
    }
}
