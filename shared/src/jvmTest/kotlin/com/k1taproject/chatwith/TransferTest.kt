package com.k1taproject.chatwith

import org.junit.Assert.*
import org.junit.Test

class TransferTest {
    private val role = Profile(name = "测试角色", persona = "活泼", memory = "周六给🦊拍照",
        endpoint = "https://private.invalid", model = "example", budget = 9000)
    private val rows = listOf(
        Message(4, "user", "你好\n🐱", time = 101, chatId = 4),
        Message(9, "assistant", "你好", time = 100, tokens = 110, latencyMs = 123, chatId = 4,
            detail = TokenDetail(220, 9000, 100, 10, 90, 10, 0.001)),
        Message(11, "assistant", "第二条", time = 102, chatId = 4),
        Message(15, "user", "再见", time = 103, chatId = 4)
    )
    private val json = Transfer.encode(RoleCopy(role, rows)).decodeToString()
    private fun read(s: String) = Transfer.read(s.byteInputStream()) { false }

    @Test fun onlyPortableFieldsAndDeliveredOrderSurvive() {
        for (excluded in listOf("private.invalid", "endpoint", "chatId", "secret", "draft", "authorization"))
            assertFalse(json.contains(excluded))
        val copy = read(json)
        assertEquals(role.copy(endpoint = Profile().endpoint), copy.profile)
        assertEquals("测试角色 · 副本 2", copy.uniqueName(listOf("测试角色", "测试角色 · 副本 1")))
        assertEquals(rows.map { it.copy(id = 0, chatId = 1) }, copy.messages)
        assertEquals(usage(rows), usage(copy.messages))
        assertEquals(90.0, usage(copy.messages).hitRate!!, 0.001)
    }

    @Test fun rejectsTruncatedUnknownMalformedOrUnorderedFiles() {
        for (corrupt in listOf(json.dropLast(2), json + "{}", "{}", json.replace("\"version\":1", "\"version\":3"),
            json.replace("\"order\":2", "\"order\":6"), json.replace("\"budget\":9000", "\"budget\":-1"),
            json.replace("\"cacheMiss\":10", "\"cacheMiss\":99"), json.replace("\"assistant\"", "\"system\""),
            json.replace("\"format\":", "\"avatar\":\"aaaa\",\"format\":"),json.replace("\"time\":101", "\"time\":null"))) {
            assertThrows(ChatError::class.java) { read(corrupt) }
        }
    }

    @Test fun removesEchoedSecretsAndAuthorization() {
        val data = RoleCopy(role.copy(persona = "Authorization: Bearer sample-value"), listOf(
            rows[0].copy(text = "prefix-private-fixture https://private.invalid")))
        val output = Transfer.encode(data, "private-fixture").decodeToString()
        for (value in listOf("private-fixture", "sample-value", "private.invalid", "Authorization")) assertFalse(output.contains(value))
    }
}
