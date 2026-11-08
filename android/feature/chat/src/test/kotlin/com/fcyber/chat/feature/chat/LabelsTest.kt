package com.fcyber.chat.feature.chat

import com.fcyber.chat.feature.messaging.Dir
import com.fcyber.chat.feature.messaging.Preview
import com.fcyber.chat.feature.messaging.ViewItem
import com.fcyber.chat.feature.messaging.ViewStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LabelsTest {
    private val wholeMessage = "the secret content of a real message, never allowed in a label"

    @Test
    fun `previewLabel for every Preview value is one of the fixed short strings, in both languages`() {
        val fixedEn = ChatStrings.en.values.toSet()
        val fixedEs = ChatStrings.es.values.toSet()
        for (p in Preview.entries) {
            assertTrue(previewLabel(p, "en") in fixedEn, "en label for $p must be a fixed string")
            assertTrue(previewLabel(p, "es") in fixedEs, "es label for $p must be a fixed string")
        }
    }

    @Test
    fun `placeholderLabel formats counts and never needs the forbidden word content`() {
        assertEquals("1 message opened and gone", placeholderLabel(ViewItem.Gone(1), "en"))
        assertEquals("5 messages opened and gone", placeholderLabel(ViewItem.Gone(5), "en"))
        assertEquals("1 mensaje venció sin abrir (3 h)", placeholderLabel(ViewItem.Expired(1), "es"))
        assertEquals("3 mensajes vencieron sin abrir (3 h)", placeholderLabel(ViewItem.Expired(3), "es"))
        assertEquals(ChatStrings.t("en", ChatKey.PEER_WIPED), placeholderLabel(ViewItem.PeerWiped, "en"))
        for (v in ChatStrings.en.values + ChatStrings.es.values) assertFalse(wholeMessage in v)
    }

    @Test
    fun `placeholderLabel is null for a real message item -- that case is rendered separately`() {
        val msg = ViewItem.Msg("m1", Dir.IN, ViewStatus.NEW)
        assertNull(placeholderLabel(msg, "en"))
    }

    @Test
    fun `isUnopenedIncoming is true only for a NEW status`() {
        assertTrue(isUnopenedIncoming(ViewItem.Msg("m", Dir.IN, ViewStatus.NEW)))
        assertFalse(isUnopenedIncoming(ViewItem.Msg("m", Dir.IN, ViewStatus.OPENED)))
        assertFalse(isUnopenedIncoming(ViewItem.Msg("m", Dir.OUT, ViewStatus.SENT)))
    }
}
