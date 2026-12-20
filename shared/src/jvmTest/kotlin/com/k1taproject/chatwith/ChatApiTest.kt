package com.k1taproject.chatwith

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatApiTest {
    private val profile = Profile("https://provider.example/v1/", "test", "云", "直率", "周末取胶卷")

    @Test fun splitOnlyOutsideQuotesAndPreservePunctuationRuns() {
        assertEquals(listOf("这个我还真没印象了……", "哪个包我也记不清", "你翻翻当时背的那个？",
            "要是记得是哪种供电的、什么颜色", "我帮你一起捋"),
            replyBubbles("这个我还真没印象了……哪个包我也记不清。\n你翻翻当时背的那个？要是记得是哪种供电的、什么颜色，我帮你一起捋。"))
        assertEquals(listOf("她说“啊？好，明天见”", "我说\"好，等你！\"", "真的？！", "嗯"),
            replyBubbles("她说“啊？好，明天见。”，我说\"好，等你！\"。真的？！嗯。"))
        assertEquals(listOf("3.14", "好...", "OK"), replyBubbles("3.14，好...OK."))
        assertTrue(replyBubbles("。，。").isEmpty())
    }

    @Test fun recoveredMessagesCannotAuthorizeWrites() {
        val valid = """{"messages":["好"],"memories":[{"op":"CREATE","text":"周日取胶卷","bubble":1}]}"""
        assertEquals(1, operations(valid, "").size)
        for (raw in listOf("说明$valid", "$valid 稍后", valid.replace(":1", ":2"),
                valid.replace("CREATE", "UNKNOWN"), valid.dropLast(1))) {
            assertEquals(listOf("好"), parseMessages(raw))
            assertTrue(operations(raw, "").isEmpty())
        }
        val states = mutableListOf<String>()
        for (raw in listOf("""{"messages":["好"]}""", """{"messages":["好"],"memories":[]}""", "好"))
            operations(raw, "") { states.add(it) }
        assertEquals(3, states.distinct().size)
    }

    @Test fun acceptsBaseAndFullEndpoint() {
        val full = "https://provider.example/v1/chat/completions"
        assertEquals(full, profile.chatUrl().toString())
        assertEquals(full, profile.copy(endpoint = full).chatUrl().toString())
        assertEquals("https://api.deepseek.com/chat/completions", Profile().chatUrl().toString())
    }

    @Test fun rejectsInsecureOrAmbiguousEndpoints() {
        listOf("http://host", "https://key@host", "https://host?token=foo", "https://host/#x", "")
            .forEach { assertNull(profile.copy(endpoint = it).chatUrl()) }
    }

    @Test fun packsMemoryIdentityAndRecentConversation() {
        val history = listOf(Message(role = "user", text = "周几"), Message(role = "assistant", text = "周六"))
        val body = ChatContext(profile, "确定吗").request(history)
        assertEquals(profile.model, body.getString("model"))
        val messages = body.getJSONArray("messages")
        val system = messages.getJSONObject(0).getString("content")
        listOf(profile.name, profile.memory, profile.persona).forEach { assertTrue(it in system) }
        assertEquals(4, messages.length())
        assertEquals("周几", messages.getJSONObject(1).getString("content"))
        assertEquals("assistant", messages.getJSONObject(2).getString("role"))
        assertFalse(system.contains("当地时间"))
        assertTrue(messages.getJSONObject(3).getString("content").endsWith("【用户消息】\n确定吗"))
    }

    private fun api(code: Int, body: String) = ChatApi(OkHttpClient.Builder().addInterceptor {
        val request = it.request()
        assertEquals("Bearer local-test", request.header("Authorization"))
        val json = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertFalse(json.contains("local-test"))
        assertEquals(profile.model, JSONObject(json).getString("model"))
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
            .message("mock").body(body.toResponseBody()).build()
    }.build())

    @Test fun structuredReplyPreservesLineBreaksAndSupportsSingleMessages() {
        assertEquals(listOf("第一行\n第二行", "好"), parseMessages("""{"messages":["第一行\n第二行","","好"]}"""))
        assertEquals(listOf("啊？"), parseMessages("```json\n{\"messages\":[\"啊？\"]}\n```"))
        assertEquals(listOf("好。明天见！"), parseMessages("好。明天见！"))
    }

    @Test fun fallsBackWithoutRenderingProtocolText() {
        assertEquals(listOf("第一段", "第二段"), parseMessages("第一段\r\n\r\n第二段"))
        assertEquals(listOf("上", "下"), parseMessages("""{"messages":"上\n下"}"""))
        assertEquals(listOf("一", "二"), parseMessages("""{"messages":["一","二" """))
        assertTrue(parseMessages("""{"messages":[]}""").isEmpty())
        assertTrue(parseMessages("""{"other":1}""").isEmpty())
    }

    @Test fun readsResponseAndUsage() = runBlocking {
        val api = api(200, """{"choices":[{"message":{"content":" 你好 "}}],"usage":{"total_tokens":56}}""")
        val answer = api.reply(profile, "local-test", emptyList(), ChatContext(profile, "hi"))
        assertEquals(listOf("你好"), answer.messages)
        assertEquals(56, answer.tokens)
        assertNotNull(answer.latencyMs)
    }

    @Test fun missingUsageIsNotZero() = runBlocking {
        val api = api(200, """{"choices":[{"message":{"content":"早"}}]}""")
        assertNull(api.reply(profile, "local-test", emptyList(), ChatContext(profile, null)).tokens)
    }

    @Test fun reportsNetworkFailureWithoutLeakingExceptionDetails() {
        for (failure in listOf(java.net.UnknownHostException("secret"), java.net.ConnectException("secret"),
            java.net.SocketTimeoutException("secret"), javax.net.ssl.SSLException("secret"))) {
            val api = ChatApi(OkHttpClient.Builder().addInterceptor { throw failure }.build())
            val error = assertThrows(ChatError::class.java) {
                runBlocking { api.reply(profile, "secret", emptyList(), ChatContext(profile, "hi")) }
            }
            assertFalse(error.message!!.contains("secret"))
        }
    }

    @Test fun ignoresProviderErrorTextAndBadResponses() {
        for (code in listOf(301, 401, 403, 402, 404, 429, 500, 200)) {
            val failure = assertThrows(ChatError::class.java) {
                runBlocking { api(code, "local-test").reply(profile, "local-test", emptyList(), ChatContext(profile, "hi")) }
            }
            assertFalse(failure.message!!.contains("local-test"))
        }
        assertThrows(ChatError::class.java) {
            runBlocking {
                api(200, """{"choices":[{"message":{"content":null}}]}""")
                    .reply(profile, "local-test", emptyList(), ChatContext(profile, "hi"))
            }
        }
    }
}
