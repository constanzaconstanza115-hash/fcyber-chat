package com.fcyber.chat.feature.qr

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class StringsTest {
    @Test
    fun `en and es cover exactly the same keys`() {
        assertEquals(QrKey.entries.toSet(), QrStrings.en.keys)
        assertEquals(QrKey.entries.toSet(), QrStrings.es.keys)
    }

    @Test
    fun `no value is blank in either language`() {
        for (v in QrStrings.en.values) assertFalse(v.isBlank())
        for (v in QrStrings.es.values) assertFalse(v.isBlank())
    }

    @Test
    fun `es has at least one accented character somewhere`() {
        val accented = "áéíóúñÁÉÍÓÚÑ"
        org.junit.jupiter.api.Assertions.assertTrue(QrStrings.es.values.any { v -> v.any { it in accented } })
    }
}
