package com.fcyber.chat.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StringsTest {
    @Test
    fun `en and es cover exactly the same keys`() {
        assertEquals(ChatKey.entries.toSet(), ChatStrings.en.keys)
        assertEquals(ChatKey.entries.toSet(), ChatStrings.es.keys)
    }

    @Test
    fun `es has at least one accented character somewhere`() {
        val accented = "áéíóúñÁÉÍÓÚÑ¿¡"
        assertTrue(ChatStrings.es.values.any { v -> v.any { it in accented } })
    }
}
