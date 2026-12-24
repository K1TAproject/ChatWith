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
            baseContext.getSharedPreferences(if (name == "profile_2") "test_second" else "test_config", Context.MODE_PRIVATE)
    }
    private val prefs = context.getSharedPreferences("test_config", Context.MODE_PRIVATE)
    private val settings = Settings(context)
    private val profile = Profile(endpoint = "https://example.invalid", memory = "周六取照片")
    private val db = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java).build()
    private val requests = mutableListOf<JSONObject>()
    private var status = 200
    private var content = "周六见"
    private var usage = JSONObject().put("total_tokens", 42)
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
            .put("usage", usage)
        Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(status)
            .message("mock").body(json.toString().toResponseBody()).build()
    }.build()
    private val store = ChatStore(db.chat(), settings, ChatApi(client))

    @After fun cleanUp() {
        store.memories.stop()
        prefs.edit().clear().commit()
        context.getSharedPreferences("profile_2", Context.MODE_PRIVATE).edit().clear().commit()
        db.close()
    }

    @Test fun roomRollsBackLinkedChanges() = runBlocking {
        store.save(profile, "fixture-key", false)
        val id = db.chat().insert(listOf(Message(role = "user", text = "周末聚会"))).single()
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_second BEFORE INSERT ON Memory WHEN NEW.number=2 BEGIN SELECT RAISE(ABORT, 'test'); END")
        content = """{"memories":[{"text":"聚会","source":$id},{"text":"周末计划","kind":"计划","source":$id}]}"""
        val book = store.memories
        book.archive.start(book.archive.plan(id, id))!!.join()
        assertTrue(db.chat().readMemories(1).none { it.number > 0 })
        assertTrue(book.items.value.isEmpty())
        assertTrue(book.ledger.value.receipts.isEmpty())
    }

    @Test fun uniqueArchiveAlarm() {
        val id = Int.MAX_VALUE
        val manager = androidx.work.WorkManager.getInstance(context.applicationContext)
        val alarm = ArchiveAlarm(context.applicationContext, id)
        val due = System.currentTimeMillis() + 600_000
        try {
            alarm.schedule(due)
            alarm.schedule(due)
            val active = manager.getWorkInfosForUniqueWork("stage-memory-$id").get(10, TimeUnit.SECONDS).filterNot { it.state.isFinished }
            assertEquals(1, active.size)
            assertEquals(androidx.work.NetworkType.CONNECTED, active.single().constraints.requiredNetworkType)
        } finally {
            alarm.remove()
        }
    }

    @Test fun dailySchedule() = runBlocking {
        store.save(profile, "fixture-key", false)
        dailyTrial(store, db.chat(), { content = it }, { requests.size })
    }

    @Test fun stageProtocol() = runBlocking {
        store.save(profile, "fixture-key", false)
        stageTrial(store, db.chat()) { content = it }
    }

    @Test fun onlineVectorInstall() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("cwDownload") == "true")
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "cw-download").toFile()
        val vectors = LocalVectors(dir)
        try {
            vectors.repairOnline()
            val result = withTimeout(660000) { vectors.state.first { !it.working } }
            assertTrue(result.label, result.ready)
            assertFalse(dir.listFiles().orEmpty().any { it.name.endsWith(".part") })
        } finally {
            vectors.close()
            dir.deleteRecursively()
        }
        Unit
    }

    @Test fun localSemanticRecall() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "cw-bundled").toFile()
        val vectors = LocalVectors(dir) { context.assets.open(BUNDLED_MODEL) }
        val engine = ChatStore(db.chat(), settings, ChatApi(client), vectors)
        try {
            val result = checkSemanticTrial(engine, vectors)
            android.util.Log.i("CWTrial", result)
            assertTrue(requests.isEmpty())
        } finally {
            engine.memories.stop()
            vectors.close()
            dir.deleteRecursively()
            Unit
        }
    }

    @Test fun automaticAndHistoricalMemoriesStayWithRole() = runBlocking {
        store.save(profile, "fixture-key", false)
        store.appendUser("我周六去取底片")
        content = """{"messages":["好"],"memories":[{"text":"周六取底片","kind":"计划","bubble":0}]}"""
        store.reply()
        val book = store.memories
        val id = db.chat().recent().last().id
        assertEquals(listOf(id), book.items.value.single().sources)
        assertTrue(db.chat().readMemories(2).isEmpty())
        assertTrue(store.preview("周六").recall!!.selected.isNotEmpty())
        content = """{"memories":[{"text":"冲洗底片","source":$id,"kind":"经历"}]}"""
        book.archive.start(book.archive.plan(id, id))
        withTimeout(5000) { book.archive.state.first { !it.busy } }
        assertEquals(1, book.ledger.value.receipts.size)
        assertEquals(2, requests.size)
        assertEquals(2, book.items.value.size)
        assertEquals(1L, db.chat().usage(1).first().calls)
        store.delete()
        assertTrue(db.chat().readMemories(1).isEmpty())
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

    @Test fun concurrentChatsKeepSeparateHistoryAndKeys() = runBlocking {
        store.save(profile, "fixture-key", false)
        val second = ChatStore(db.chat(), Settings(context, 2), ChatApi(client))
        second.save(profile.copy(name = "林舟", model = "another", endpoint = "https://second.invalid",
            memory = "周日听音乐"), "fixture-second", false)
        assertEquals("fixture-key", settings.key())
        assertEquals("fixture-second", second.settings.key())
        store.appendUser("周六")
        release = CountDownLatch(1)
        val first = async { store.reply() }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
            second.appendUser("周日")
            assertEquals("周六", db.chat().unanswered(1).single().text)
        } finally {
            release.countDown()
        }
        first.await()
        second.reply()
        assertEquals("another", requests.last().getString("model"))
        val messages = requests.last().getJSONArray("messages")
        assertEquals(2, messages.length())
        assertTrue(messages.toString().contains("周日听音乐"))
        assertFalse(messages.toString().contains("周六"))
        assertEquals(listOf(2, 1), db.chat().previews().first().map { it.chatId })
        assertEquals(1L, db.chat().usage(1).first().calls)
        second.clear()
        assertEquals(0L, db.chat().usage(2).first().calls)
        assertEquals(2, db.chat().recent().size)
    }

    @Test fun structuredAndPlainTextMatchDesktop() = runBlocking {
        store.save(profile, "fixture-key", false)
        for ((input, reply) in listOf("第一轮" to """{"messages":["好","回头见"]}""", "第二轮" to "好\n回头见")) {
            content = reply
            store.appendUser(input)
            store.reply()
            assertEquals(listOf("回头见", "好", input), db.chat().recent().take(3).map { it.text })
        }
        assertEquals(2, requests.size)
        assertEquals(2L, db.chat().usage(1).first().calls)
    }

    @Test fun usageCountsFirstBubbleAndSkipsUnreportedTokens() = runBlocking {
        db.chat().insert(listOf(
            Message(role = "assistant", text = "一", latencyMs = 200, tokens = 42),
            Message(role = "assistant", text = "二"),
            Message(role = "assistant", text = "三", latencyMs = 400),
            Message(role = "assistant", text = "四", latencyMs = 600, tokens = 100, chatId = 2)
        ))
        assertEquals(Usage(2, 1, 42, 300.0), db.chat().usage(1).first())
        assertEquals("三", db.chat().lastReply(1).first()?.text)
        assertEquals(Usage(1, 1, 100, 600.0), db.chat().usage(2).first())
    }

    @Test fun cacheCoverageWeightsOnlyPairedMeasurements() = runBlocking {
        store.save(profile, "fixture-key", false)
        usage = JSONObject("""{"prompt_tokens":100,"completion_tokens":12,"total_tokens":112,
            "prompt_cache_hit_tokens":90,"prompt_cache_miss_tokens":10}""")
        store.appendUser("你好")
        store.reply()
        usage = JSONObject("""{"prompt_tokens":900,"prompt_tokens_details":{"cached_tokens":0}}""")
        store.reply(settings.version)
        db.chat().insert(listOf(Message(role = "assistant", text = "旧记录", tokens = 65, latencyMs = 5)))
        val stats = db.chat().usage(1).first()
        assertEquals(3L, stats.calls)
        assertEquals(2L, stats.reported)
        assertEquals(177L, stats.tokens)
        assertEquals(2L, stats.cacheCalls)
        assertEquals(9.0, stats.hitRate!!, 0.001)
        assertEquals(900, db.chat().recent()[1].detail?.cacheMiss)
        store.clear()
        assertNull(db.chat().usage(1).first().hitRate)
    }

    @Test fun overBudgetKeepsPendingInputAndCanRetry() = runBlocking {
        val input = "请保留原文".repeat(150)
        store.save(profile.copy(budget = 500), "fixture-key", false)
        store.appendUser(input)
        assertTrue(runCatching { store.reply() }.exceptionOrNull() is ChatError)
        assertTrue(requests.isEmpty())
        assertEquals(input, db.chat().unanswered().single().text)
        // Even 1500 cannot accommodate this message plus the memory protocol.
        store.save(profile.copy(budget = 1500), "", false)
        assertTrue(runCatching { store.reply() }.exceptionOrNull() is ChatError)
        assertTrue(requests.isEmpty())
        assertEquals(input, db.chat().unanswered().single().text)
        store.save(profile.copy(budget = 2200), "", false)
        store.reply()
        assertEquals(2200, db.chat().lastReply(1).first()?.detail?.inputBudget)
        assertTrue(requests.single().getJSONArray("messages").getJSONObject(1).getString("content").endsWith(input))
    }

    @Test fun deletingDuringReplyErasesOnlyThatRole() = runBlocking {
        store.save(profile.copy(avatar = "local-avatar", budget = 8000), "fixture-key", false)
        assertEquals("local-avatar", Settings(context).profile().avatar)
        val other = ChatStore(db.chat(), Settings(context, 2), ChatApi(client))
        other.save(profile, "fixture-second", false)
        other.appendUser("保留")
        store.appendUser("测试")
        release = CountDownLatch(1)
        val response = async { runCatching { store.reply() } }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
            store.delete()
        } finally {
            release.countDown()
        }
        assertTrue(response.await().isFailure)
        assertFalse(requests.single().toString().contains("local-avatar"))
        assertFalse(settings.hasKey)
        assertEquals(Profile(), settings.profile())
        assertTrue(db.chat().recent().isEmpty())
        assertEquals("保留", db.chat().recent(chatId = 2).single().text)
        assertEquals("fixture-second", other.settings.key())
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
        assertEquals("""{"messages":["周六见"],"memories":[]}""", second.getJSONObject(2).getString("content"))
        assertEquals("在哪见", second.getJSONObject(3).getString("content").substringAfter("【用户消息】\n"))
        store.reply(settings.version)
        assertEquals(5, db.chat().recent().size)
        store.clear()
        assertTrue(db.chat().recent().isEmpty())
    }

    @Test fun draftIdleWindowDelaysOneMergedRequest() = runBlocking {
        store.save(profile, "fixture-key", false)
        store.appendUser("第一条")
        store.appendUser("第二条")
        store.timing.edited(true)
        val response = async { store.reply(merge = true) }
        kotlinx.coroutines.delay(1000)
        store.timing.edited(true)
        withContext(Dispatchers.IO) {
            assertFalse(started.await(7500, TimeUnit.MILLISECONDS))
            assertTrue(started.await(3000, TimeUnit.MILLISECONDS))
        }
        response.await()
        val messages = requests.single().getJSONArray("messages")
        assertEquals("第一条\n第二条", messages.getJSONObject(1).getString("content").substringAfter("【用户消息】\n"))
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
        assertEquals("等一下\n还有一件事\n周六见", messages.getJSONObject(1).getString("content").substringAfter("【用户消息】\n"))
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

    @Test fun shortHistorySpansPagesWithoutDeletingOldMessages() = runBlocking {
        store.save(profile, "fixture-key", false)
        db.chat().insert((1..100).map { Message(role = if (it % 2 == 1) "user" else "assistant", text = "$it") })
        store.appendUser("继续")
        store.reply()
        val messages = requests.single().getJSONArray("messages")
        assertEquals(102, messages.length())
        assertEquals("1", messages.getJSONObject(1).getString("content"))
        assertEquals("""{"messages":["100"],"memories":[]}""", messages.getJSONObject(100).getString("content"))
        assertEquals(102, db.chat().observe().first().size)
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
        assertEquals(listOf("嗯", "上", "下", "好"), rows.map { it.text })
        assertTrue(rows.zipWithNext().all { (a,b) -> b.id > a.id && b.time > a.time })
        assertEquals(42, rows.mapNotNull { it.tokens }.single())
        assertEquals(DEFAULT_BUDGET, rows.mapNotNull { it.detail }.single().inputBudget)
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
        assertEquals("""{"messages":["啊？"],"memories":[]}""", context.getJSONObject(2).getString("content"))
        assertEquals("找到了", context.getJSONObject(3).getString("content").substringAfter("【用户消息】\n"))
        assertEquals(4, db.chat().recent().size)
    }
}
