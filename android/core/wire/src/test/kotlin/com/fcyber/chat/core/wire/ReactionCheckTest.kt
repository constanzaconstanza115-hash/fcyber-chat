package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReactionCheckTest {
    @Test
    fun emojiAccepted() {
        for (e in listOf("", "❤️", "👍🏽", "👨‍👩‍👧", "🇩🇴", "1️⃣", "😂", "🙏")) {
            assertTrue(Primitives.isAcceptableReaction(e), "should accept '$e'")
        }
    }

    @Test
    fun textAndTricksRefused() {
        for (e in listOf("PAGA", "ok", "a😂", "😂 ", "‮😂", "⁦x", "‏", "\n", "\u0000", "", " ")) {
            assertFalse(Primitives.isAcceptableReaction(e), "should refuse '$e'")
        }
    }
}
