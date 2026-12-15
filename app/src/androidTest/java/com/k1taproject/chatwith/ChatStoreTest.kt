package com.k1taproject.chatwith

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ChatStoreTest {
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getSharedPreferences(name: String, mode: Int) =
            baseContext.getSharedPreferences("test_config", Context.MODE_PRIVATE)
    }
    private val prefs = context.getSharedPreferences("test_config", Context.MODE_PRIVATE)
    private val settings = Settings(context)
    private val profile = Profile(endpoint = "https://example.invalid", memory = "周六取照片")
    private val db = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java).build()
    private val requests = mutableListOf<JSONObject>()
    private var status = 200
    private var content = "周六见"
    private val started = CountDownLatch(1)
    private var release = CountDownLatch(0)
    private val client = OkHttpClient.Builder().addInterceptor {
        val body = Buffer()
        it.request().body!!.writeTo(body)
        requests.add(JSONObject(body.readUtf8()))
        started.countDown()
        check(release.await(5, TimeUnit.SECONDS))
        val message = JSONObject().put("content", content)
        val json = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message)))
            .put("usage", JSONObject().put("total_tokens", 42))
        Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(status)
            .message("mock").body(json.toString().toResponseBody()).build()
    }.build()
    private val store = ChatStore(db.chat(), settings, ChatApi(client))

    @After fun cleanUp() {
        prefs.edit().clear().commit()
        db.close()
    }

    @Test fun secretRoundTripAndHostChange() {
        settings.save(profile, "fixture-key", false)
        assertFalse(prefs.all.toString().contains("fixture-key"))
        val restored = Settings(context)
        assertEquals(profile, restored.profile())
        assertEquals("fixture-key", restored.key())
        try {
            restored.save(Profile(), "", false)
            fail("Reused key for a new endpoint")
        } catch (_: ChatError) {
            assertEquals(profile, restored.profile())
        }
        restored.save(profile, "", true)
        assertFalse(restored.hasKey)
    }

    @Test fun multiTurnAndProactiveMessage() = runBlocking {
        store.save(profile, "fixture-key", false)
        store.appendUser("哪天见")
        store.reply()
        store.appendUser("在哪见")
        store.reply()
        val second = requests[1].getJSONArray("messages")
        assertTrue(second.getJSONObject(0).getString("content").contains(profile.memory))
        assertEquals("哪天见", second.getJSONObject(1).getString("content"))
        assertEquals("周六见", second.getJSONObject(2).getString("content"))
        assertEquals("在哪见", second.getJSONObject(3).getString("content"))
        store.reply(settings.version)
        assertEquals(5, db.chat().recent().size)
        store.clear()
        assertTrue(db.chat().recent().isEmpty())
    }

    @Test fun showsMessageBeforeReply() = runBlocking {
        store.save(profile, "fixture-key", false)
        release = CountDownLatch(1)
        store.appendUser("消息先显示")
        val response = async { store.reply() }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
            assertEquals(listOf("消息先显示"), db.chat().recent().map { it.text })
        } finally {
            release.countDown()
        }
        response.await()
        assertEquals(2, db.chat().recent().size)
    }

    @Test fun interruptAndCombineWithoutStaleAnswer() = runBlocking {
        store.save(profile, "fixture-key", false)
        store.appendUser("等一下")
        release = CountDownLatch(1)
        val first = async { runCatching { store.reply() } }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
            withTimeout(2000) { store.appendUser("还有一件事") }
        } finally {
            release.countDown()
        }
        assertTrue(first.await().exceptionOrNull() is ChatError)
        assertTrue(runCatching { store.reply(settings.version) }.exceptionOrNull() is ChatError)
        store.appendUser("周六见")
        store.reply()
        val messages = requests.last().getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("等一下\n还有一件事\n周六见", messages.getJSONObject(1).getString("content"))
        assertEquals(listOf("user", "user", "user", "assistant"), db.chat().recent().asReversed().map { it.role })
        assertEquals(2, requests.size)
    }

    @Test fun staleProbeIsSkippedAndFailedMessagesCanRetry() = runBlocking {
        store.save(profile, "fixture-key", false)
        val version = settings.version
        store.save(profile.copy(name = "阿云"), "", false)
        try {
            store.reply(version)
            fail("Used edited profile")
        } catch (_: ChatError) {
            assertTrue(requests.isEmpty())
        }
        status = 401
        try {
            store.appendUser("你好")
            store.reply()
            fail("Unexpected success")
        } catch (_: ChatError) {
            assertEquals("你好", db.chat().unanswered().single().text)
        }
        status = 200
        store.reply()
        assertTrue(db.chat().unanswered().isEmpty())
        assertEquals(2, db.chat().recent().size)
    }

    @Test fun limitsApiHistoryWithoutDeletingOldMessages() = runBlocking {
        store.save(profile, "fixture-key", false)
        db.chat().insert((1..24).map { Message(role = if (it % 2 == 1) "user" else "assistant", text = "$it") })
        store.appendUser("继续")
        store.reply()
        val messages = requests.single().getJSONArray("messages")
        assertEquals(22, messages.length())
        assertEquals("5", messages.getJSONObject(1).getString("content"))
        assertEquals("24", messages.getJSONObject(20).getString("content"))
    }

    @Test fun queuePersistsEachBubbleOnlyWhenDelivered() = runBlocking {
        store.save(profile, "fixture-key", false)
        store.appendUser("你好")
        content = """{"messages":["嗯","上\n下","好"]}"""
        val task = async { store.reply() }
        withTimeout(3000) { db.chat().observe().first { it.size == 2 } }
        assertEquals(listOf("嗯", "你好"), db.chat().recent().map { it.text })
        task.await()
        val rows = db.chat().recent().dropLast(1).asReversed()
        assertEquals(listOf("嗯", "上\n下", "好"), rows.map { it.text })
        assertTrue(rows.zipWithNext().all { (a,b) -> b.id > a.id && b.time > a.time })
        assertEquals(42, rows.mapNotNull { it.tokens }.single())
        assertEquals(1, rows.count { it.latencyMs != null })
        assertEquals(1, requests.size)
    }

    @Test fun sentInterruptionKeepsOnlyDeliveredPartInHistory() = runBlocking {
        store.save(profile, "fixture-key", false)
        store.appendUser("忘带电池")
        content = """{"messages":["啊？","此条不能入库","还有这条"]}"""
        val task = async { runCatching { store.reply() } }
        withTimeout(3000) { db.chat().observe().first { it.size == 2 } }
        store.timing.edited(true)
        store.appendUser("找到了")
        assertTrue(task.await().isFailure)
        store.timing.edited(false)
        content = "好"
        store.reply()
        val context = requests.last().getJSONArray("messages")
        assertEquals(4, context.length())
        assertEquals("啊？", context.getJSONObject(2).getString("content"))
        assertEquals("找到了", context.getJSONObject(3).getString("content"))
        assertEquals(4, db.chat().recent().size)
    }
}
