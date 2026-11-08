package com.fcyber.chat.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StringsTest {
    @Test
    fun `en and es cover exactly the same keys`() {
        assertEquals(SettingsKey.entries.toSet(), SettingsStrings.en.keys)
        assertEquals(SettingsKey.entries.toSet(), SettingsStrings.es.keys)
    }

    @Test
    fun `no value is blank in either language`() {
        for (v in SettingsStrings.en.values) assertFalse(v.isBlank())
        for (v in SettingsStrings.es.values) assertFalse(v.isBlank())
    }

    @Test
    fun `es has at least one accented character somewhere`() {
        val accented = "áéíóúñÁÉÍÓÚÑ"
        assertTrue(SettingsStrings.es.values.any { v -> v.any { it in accented } })
    }
}
