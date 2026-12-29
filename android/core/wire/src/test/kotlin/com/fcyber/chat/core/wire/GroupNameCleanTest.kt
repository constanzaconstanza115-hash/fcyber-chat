package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Audit 22 (2026-12-28): group names from another phone are cleaned before they are shown. */
class GroupNameCleanTest {
    @Test
    fun `normal names stay as they are`() {
        assertEquals("Familia 🏠", Primitives.cleanGroupName("Familia 🏠"))
        assertEquals("Trabajo del lunes", Primitives.cleanGroupName("  Trabajo   del\nlunes "))
    }

    @Test
    fun `invisible and direction characters are dropped`() {
        assertEquals("Familia", Primitives.cleanGroupName("Fam​il‮ia⁦"))
        assertEquals("", Primitives.cleanGroupName("‮​\u0007"))
    }

    @Test
    fun `long names are capped without splitting an emoji`() {
        val long = "a".repeat(47) + "😀😀"
        val c = Primitives.cleanGroupName(long)
        assertTrue(c.length <= Primitives.MAX_GROUP_NAME)
        assertTrue(!Character.isHighSurrogate(c.last()))
        assertEquals(48, Primitives.cleanGroupName("b".repeat(5000)).length)
    }
}
