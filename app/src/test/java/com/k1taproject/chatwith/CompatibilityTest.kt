package com.k1taproject.chatwith

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class CompatibilityTest {
    @Test fun legacyTotalDoesNotCreateCacheHits() {
        val old = MessageRow(role = "assistant", text = "收到", time = 100, tokens = 88, latencyMs = 500, chatId = 4)
        assertEquals(Usage(1, 1, 88, 500.0), usage(listOf(old.domain())))
        assertEquals(4, old.domain().chatId)
    }

    @Test fun roomMappingPreservesContext() {
        val row = MessageRow(id = 9, role = "user", text = "你好\n🎞", time = 1234, chatId = 3)
        val clock = LocalDateTime.of(2026, 12, 18, 12, 34)
        val actual = ChatContext(Profile(), "继续", clock).request(listOf(row.domain()))
        val expected = ChatContext(Profile(), "继续", clock).request(listOf(Message(role = "user", text = "你好\n🎞", time = 1234)))
        assertEquals(1234L, row.domain().time)
        assertEquals(expected.toString(), actual.toString())
    }
}
