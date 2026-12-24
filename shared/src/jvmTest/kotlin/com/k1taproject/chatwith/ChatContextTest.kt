package com.k1taproject.chatwith

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ChatContextTest {
    private val profile = Profile(avatar = "private-image", memory = "周日取胶卷")
    private val now = LocalDateTime.of(2026, 12, 18, 12, 30)
    private val rows = (1L..120L).map {
        Message(id = it, role = if (it % 4 in 1L..2L) "user" else "assistant", text = "消息$it")
    }

    private fun LocalDateTime.millis() = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun solsticeBelongsToItsOriginalDayEvenOnProactiveRequests() {
        val winter = LocalDateTime.of(2026, 12, 22, 18, 30)
        val history = listOf(
            Message(role = "user", text = "今天冬至", time = winter.millis()),
            Message(role = "assistant", text = "冬至吃什么呀", time = winter.plusMinutes(1).millis()))
        for (input in listOf("我回来了", null)) {
            val ctx = ChatContext(profile, input, winter.plusDays(2))
            val messages = ctx.request(history).getJSONArray("messages")
            val last = messages.getJSONObject(3).getString("content")
            assertTrue("2026-12-24" in last && "星期四" in last)
            assertTrue("2026-12-22" in messages.getJSONObject(1).getString("content"))
            assertTrue("2026-12-22" in messages.getJSONObject(2).getString("content"))
            assertTrue("节日" in messages.getJSONObject(0).getString("content"))
            assertEquals(ctx.estimate(history), 3 + (0 until messages.length()).sumOf {
                messageTokens(messages.getJSONObject(it).getString("content"))
            })
        }
    }

    @Test fun midnightKeepsEachBubbleOnItsOwnDateAndWithinBudget() = runBlocking {
        val zone = ZoneId.of("Asia/Shanghai")
        val midnight = LocalDateTime.of(2027, 1, 1, 0, 0)
        val ms = midnight.atZone(zone).toInstant().toEpochMilli()
        val history = listOf(
            Message(id = 1, role = "user", text = "快跨年了", time = ms - 2000),
            Message(id = 2, role = "assistant", text = "倒数", time = ms - 1000, latencyMs = 1500),
            Message(id = 3, role = "assistant", text = "新年好", time = ms))
        val ctx = ChatContext(profile, "你好", midnight, previous = history.last(), zone = zone)
        val request = ctx.request(history).getJSONArray("messages")
        assertEquals(5, request.length())
        assertEquals("2026-12-31", JSONObject(request.getJSONObject(2).getString("content")).getString("date"))
        assertFalse(JSONObject(request.getJSONObject(3).getString("content")).has("date"))
        assertTrue("2027-01-01" in request.getJSONObject(4).getString("content"))
        val exact = ctx.estimate(history)
        assertEquals(exact, 3 + (0 until request.length()).sumOf {
            messageTokens(request.getJSONObject(it).getString("content"))
        })
        suspend fun select(budget: Int) = ChatContext(profile.copy(budget = budget), "你好", midnight,
            previous = history.last(), zone = zone).selectHistory(4) { id -> history.filter { it.id < id }.takeLast(1) }
        assertEquals(history, select(exact))
        assertTrue(select(exact - 1).isEmpty())
    }

    @Test fun formatIsProviderScopedAndBubblesAreDeliveredHistoryOnly() {
        val history = rows.take(4) + rows.last().copy(latencyMs = 12, text = "另一轮")
        val ctx = ChatContext(profile, "继续", now)
        val body = ctx.request(history)
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        val array = body.getJSONArray("messages")
        val first = JSONObject(array.getJSONObject(3).getString("content"))
        assertEquals(listOf("消息3", "消息4"), first.getJSONArray("messages").toList())
        assertEquals(0, first.getJSONArray("memories").length())
        assertTrue("另一轮" in array.getJSONObject(4).getString("content"))
        assertEquals(ctx.estimate(history), 3 + (0 until array.length()).sumOf {
            messageTokens(array.getJSONObject(it).getString("content"))
        })
        for (other in listOf(profile.copy(endpoint = "https://api.deepseek.com.example"),
                profile.copy(model = "unknown"))) {
            assertFalse(ChatContext(other, null).request(history).has("response_format"))
        }
    }

    @Test fun timeAndChangingInputLeaveCommonPrefixAlone() {
        fun build(at: LocalDateTime, p: Profile, size: Int, input: String?) =
            ChatContext(p, input, at).request(rows.take(size)).getJSONArray("messages")
        val a = build(now, profile, 4, "继续")
        val b = build(now.plusMinutes(1), profile, 8, "下次呢")
        for (i in 0..3) assertEquals(a.getJSONObject(i).toString(), b.getJSONObject(i).toString())
        assertNotEquals(a.getJSONObject(4).toString(), b.getJSONObject(7).toString())
        assertFalse(b.toString().contains("private-image"))
        assertTrue(b.getJSONObject(7).getString("content").contains("12:31"))
        val probe = build(now, profile.copy(persona = "简短"), 0, null)
        assertTrue(probe.getJSONObject(0).getString("content").contains("简短"))
        assertTrue(probe.getJSONObject(1).getString("content").contains("应用触发"))
    }

    @Test fun keepsWholeTurnsAcrossPageBoundariesAndLeavesSpaceForGrowth() = runBlocking {
        val base = ChatContext(profile, "继续", now)
        val limit = base.estimate(rows.takeLast(83))
        val context = ChatContext(profile.copy(budget = limit), "继续", now)
        suspend fun select(end: Long) = context.selectHistory(end) { id ->
            rows.filter { it.id < id }.takeLast(7).asReversed()
        }
        val first = select(117)
        val second = select(121)
        assertEquals(first.first().id, second.first().id)
        assertEquals(1L, first.first().id % 4)
        assertEquals(rows.takeLast(second.size), second)
        assertTrue(context.estimate(second) <= limit)
        assertTrue(second.size > 20)
    }

    @Test fun longInputStaysWholeAndExpensiveHistoryIsOmitted() = runBlocking {
        val long = "很长的句子".repeat(250) + "\nAnd one more 😊"
        val base = ChatContext(profile, long, now)
        val required = base.estimate(emptyList())
        val context = ChatContext(profile.copy(budget = required + 20), long, now)
        val history = context.selectHistory(10) {
            listOf(Message(id = 2, role = "assistant", text = "好"), Message(id = 1, role = "user", text = long))
        }
        assertTrue(history.isEmpty())
        assertTrue(context.request(history).getJSONArray("messages").getJSONObject(1)
            .getString("content").endsWith(long))
        assertThrows(ChatError::class.java) { ChatContext(profile.copy(budget = required - 1), long, now) }
        assertTrue(messageTokens("good") < messageTokens("好的呀😊"))
        assertTrue(required > 500)
    }

    @Test fun separatesUnknownZeroAndInvalidUsage() {
        fun detail(value: String) = tokenDetail(JSONObject(value), profile, 456)
        assertNull(detail("{}").cacheHit)
        assertNull(detail("""{"total_tokens":3}""").inputTokens)
        assertNull(detail("""{"prompt_tokens":12,"prompt_cache_hit_tokens":-1}""").cacheHit)
        assertNull(detail("""{"prompt_tokens":12,"prompt_cache_hit_tokens":10,"prompt_cache_miss_tokens":8}""").cacheHit)
        assertNull(detail("""{"prompt_tokens":12,"prompt_tokens_details":{"cached_tokens":13}}""").cacheHit)
        assertNull(detail("""{"prompt_tokens":99999999999}""").inputTokens)
        assertNull(detail("""{"completion_tokens":1.5}""").outputTokens)
        val zero = detail("""{"prompt_tokens":20,"prompt_tokens_details":{"cached_tokens":0}}""")
        assertEquals(0, zero.cacheHit)
        assertEquals(20, zero.cacheMiss)
        assertNull(zero.offPeakYuan)
    }

    @Test fun pricesOnlyRecognizedOfficialModelsWithCompleteUsage() {
        val usage = JSONObject("""{"prompt_tokens":100,"completion_tokens":25,"prompt_cache_hit_tokens":90,
            "prompt_cache_miss_tokens":10,"prompt_tokens_details":{"cached_tokens":100}}""")
        val detail = tokenDetail(usage, profile, 110)
        assertEquals(90, detail.cacheHit)
        assertEquals(10, detail.cacheMiss)
        assertEquals(0.0001118, detail.offPeakYuan!!, 1e-12)
        assertNull(tokenDetail(usage, profile.copy(endpoint = "https://proxy.example"), 110).offPeakYuan)
        assertNull(tokenDetail(usage, profile.copy(model = "unknown"), 110).offPeakYuan)
    }
}
