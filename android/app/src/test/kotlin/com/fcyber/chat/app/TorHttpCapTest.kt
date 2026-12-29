package com.fcyber.chat.app

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Audit 20 (2026-12-28): update downloads are size-capped. */
class TorHttpCapTest {
    @Test
    fun `small reads stop past the cap`() {
        val ok = ByteArray(1000) { it.toByte() }
        assertArrayEquals(ok, TorHttp.readCapped(ByteArrayInputStream(ok), 1000))
        assertNull(TorHttp.readCapped(ByteArrayInputStream(ByteArray(1001)), 1000))
    }

    @Test
    fun `downloads stop past the cap`() {
        val out = ByteArrayOutputStream()
        assertTrue(TorHttp.copyCapped(ByteArrayInputStream(ByteArray(200_000)), out, 200_000))
        assertEquals(200_000, out.size())
        assertFalse(TorHttp.copyCapped(ByteArrayInputStream(ByteArray(200_001)), ByteArrayOutputStream(), 200_000))
    }
}
