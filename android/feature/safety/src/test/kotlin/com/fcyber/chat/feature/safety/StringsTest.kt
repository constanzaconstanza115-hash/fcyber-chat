package com.fcyber.chat.feature.safety

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StringsTest {
    @Test
    fun `en and es cover exactly the same keys`() {
        assertEquals(SafetyKey.entries.toSet(), SafetyStrings.en.keys)
        assertEquals(SafetyKey.entries.toSet(), SafetyStrings.es.keys)
    }

    @Test
    fun `no value is blank in either language`() {
        for (v in SafetyStrings.en.values) assertFalse(v.isBlank())
        for (v in SafetyStrings.es.values) assertFalse(v.isBlank())
    }

    @Test
    fun `es has at least one accented character somewhere`() {
        val accented = "áéíóúñÁÉÍÓÚÑ"
        assertTrue(SafetyStrings.es.values.any { v -> v.any { it in accented } })
    }
}
