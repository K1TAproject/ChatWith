package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files


class DesktopTest {
    @get:Rule val folder = TemporaryFolder()
    private val secret = "private-fixture-013"
    private val role = Profile(name = "阿澄", endpoint = "https://private.invalid/v1", memory = "周末去取胶卷📷", budget = 8200)
    private val requests = mutableListOf<JSONObject>()
    private var content = """{"messages":["嗯","明天再聊","晚安"]}"""
    private var status = 200
    private var intercept: (okhttp3.Request) -> Unit = {}
    private val api = ChatApi(OkHttpClient.Builder().addInterceptor { chain ->
        val buffer = Buffer()
        chain.request().body!!.writeTo(buffer)
        requests.add(JSONObject(buffer.readUtf8()))
        intercept(chain.request())
        val usage = JSONObject("""{"total_tokens":120,"prompt_tokens":100,"completion_tokens":20,
            "prompt_cache_hit_tokens":90,"prompt_cache_miss_tokens":10}""")
        val payload = JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
            JSONObject().put("content", content)))).put("usage", usage).put("authorization", "Bearer $secret")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("mock")
            .body(payload.toString().toResponseBody()).build()
    }.build())

    @Test fun stageProtocol() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role, secret)
            val engine = ChatEngine(db, db.Connection(id), api)
            stageTrial(engine, db) { content = it }
            engine.memories.stop()
        }
    }

    @Test fun twoDaysLaterThePreviewAndSentRequestDistinguishOldToday() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role, secret)
            val engine = ChatEngine(db, db.Connection(id), api)
            val now = java.time.ZonedDateTime.now()
            val old = now.minusDays(2)
            val stamp = old.toInstant().toEpochMilli()
            val ids = db.insert(listOf(
                Message(chatId = id, role = "user", text = "今天是冬至", time = stamp),
                Message(chatId = id, role = "assistant", text = "晚上吃饺子吗", time = stamp),
                Message(chatId = id, role = "user", text = "我回来了", time = stamp)))
            val preview = engine.preview("最近好吗")
            assertTrue(preview.clock.contains("相隔2个日历日"))
            assertTrue(preview.clock.contains("第1条"))
            assertTrue(requests.isEmpty())
            val stage = engine.memories.archive.preview(ids.first(), ids.last())
            assertTrue(stage.request.contains(now.toLocalDate().toString()))
            assertTrue(stage.request.contains(old.toLocalDate().toString()))
            engine.appendUser("最近好吗")
            content = """{"messages":["好呀"],"memories":[]}"""
            engine.reply()
            val payload = requests.single().getJSONArray("messages")
            val last = payload.getJSONObject(payload.length() - 1).getString("content")
            assertTrue(last.contains("相隔2个日历日") && last.contains("第1条"))
            assertTrue(last.endsWith("【用户消息】\n我回来了\n最近好吗"))
            engine.memories.stop()
        }
    }

    @Test fun incrementalWindowsPreviewAndReadOnlyEvidence() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role, secret)
            val engine = ChatEngine(db, db.Connection(id), api, TraceBook())
            val book = engine.memories
            val archive = book.archive
            val ids = db.insert((1..8).map { Message(chatId = id,
                role = if (it % 2 == 1) "user" else "assistant", text = "中段样本$it") })
            book.save(Memory(text = "中段样本三", sources = listOf(ids[2])))
            book.save(Memory(text = "无关球赛"))
            val before = db.readMemories(id)
            val preview = archive.preview(ids[2], ids[3])
            assertTrue(preview.context.contains("中段样本2"))
            assertFalse(preview.request.contains("中段样本5"))
            assertFalse(preview.request.contains("无关球赛"))
            assertTrue(preview.request.contains("中段样本三"))
            assertEquals(before, db.readMemories(id))
            assertTrue(requests.isEmpty())
            val p = archive.plan(ids[2], ids[3])
            content = """{"memories":[{"op":"REINFORCE","id":1,"sources":[${ids[1]}]}]}"""
            archive.start(p)!!.join()
            assertTrue(book.ledger.value.receipts.isEmpty())
            assertEquals(1, book.items.value.single { it.id == 1L }.revision)
            content = """{"memories":[]}"""
            archive.start(p)!!.join()
            assertEquals(2, requests.size)
            assertTrue(archive.traces.value.last().request == preview.request)
            assertFalse(archive.traces.value.toString().contains(secret))
            val gaps = archive.plan(1, 8)
            assertEquals(2, gaps.calls)
            assertEquals(6, gaps.count)
            assertEquals(2, gaps.skipped)
            archive.start(gaps)!!.join()
            assertTrue(ids.all(book.ledger.value::contains))
            assertTrue(runCatching { archive.plan(1, 8) }.isFailure)
            println("stage calls=${requests.size}, estimate=${preview.estimate}, actual=${book.ledger.value.receipts.sumOf { it.tokens ?: 0 }}")
            book.stop()
        }
    }

    @Test fun dailySchedule() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val engine = ChatEngine(db, db.Connection(db.create(role, secret)), api)
            dailyTrial(engine, db, { content = it }, { requests.size })
            assertTrue(requests.first().has("max_tokens"))
            assertEquals(120, engine.memories.ledger.value.auto.charges.single().tokens)
            engine.memories.stop()
        }
    }

    @Test fun automaticRestartFailureAndVersionGuard() = runBlocking {
        val dir = folder.root.toPath()
        val id = WindowsDb(dir).use { db ->
            val id = db.create(role, secret)
            val engine = ChatEngine(db, db.Connection(id), api)
            val auto = engine.memories.automatic
            auto.configure(true, 3, 20000)
            db.insert(listOf(Message(chatId = id, role = "user", text = "旧积压", time = 1000)))
            status = 429
            auto.checkDue()
            auto.checkDue()
            assertEquals(1, requests.size)
            assertTrue(engine.memories.ledger.value.receipts.isEmpty())
            assertTrue(engine.memories.ledger.value.auto.charges.single().estimated)
            engine.memories.stop()
            id
        }
        WindowsDb(dir).use { db ->
            val engine = ChatEngine(db, db.Connection(id), api)
            val auto = engine.memories.automatic
            auto.checkDue()
            assertEquals(1, requests.size)
            engine.save(role.copy(model = "changed"), "", false)
            assertTrue(auto.checkDue().label.contains("更改"))
            status = 200
            content = """{"memories":[]}"""
            auto.configure(true, 3, 20000)
            auto.checkDue()
            assertEquals(2, requests.size)
            assertEquals(2, engine.memories.ledger.value.auto.charges.size)
            assertEquals(1, engine.memories.ledger.value.receipts.size)
            engine.memories.stop()
        }
    }

    @Test fun manualAndAutomaticRaceAndUserEdit() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val engine = ChatEngine(db, db.Connection(db.create(role, secret)), api)
            val book = engine.memories
            book.automatic.configure(true, 3, 20000)
            book.save(Memory(text = "他喜欢出门", kind = "印象"))
            db.insert(listOf(Message(chatId = engine.id, role = "user", text = "出门", time = 1000)))
            val start = CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            content = """{"memories":[{"op":"UPDATE","id":1,"sources":[1],"text":"他不喜欢出门"}]}"""
            intercept = { start.complete(Unit); release.await(4, java.util.concurrent.TimeUnit.SECONDS) }
            val plan = book.archive.plan(1, 1)
            val job = async { book.automatic.checkDue() }
            withTimeout(4000) { start.await() }
            assertNull(book.archive.start(plan))
            withTimeout(2000) {
                engine.appendUser("继续聊")
                book.save(book.items.value.single().copy(text = "用户手动修正", locked = true))
            }
            release.countDown()
            job.await()
            assertTrue(book.ledger.value.receipts.isEmpty())
            assertEquals("用户手动修正", book.items.value.single().text)
            assertEquals(1, requests.size)
            assertEquals(2, book.messages().size)
            book.stop()
        }
    }

    @Test fun compareStageBatchCostsAndFilterDuplicates() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val engine = ChatEngine(db, db.Connection(db.create(role, secret)), api)
            val book = engine.memories
            val rows = List(30) { i -> Message(chatId = engine.id, role = if (i % 2 == 0) "user" else "assistant",
                text = if (i % 2 == 0) "第${i / 2 + 1}天，我喜欢和熟人出门。" else "那就约几个熟人吧。") }
            val ids = db.insert(rows)
            val archive = book.archive
            assertEquals(0, requests.size)
            val one = archive.plan(ids.first(), ids.last())
            val parts = ids.chunked(10).map { archive.plan(it.first(), it.last()) }
            val operations = """{"op":"CREATE","text":"喜欢和熟人出门","sources":[1],"kind":"偏好"}"""
            content = """{"memories":[$operations,{"op":"CREATE","kind":"偏好","text":"偏爱熟人一起外出","sources":[1]}]}"""
            archive.start(one)!!.join()
            assertEquals(1, book.items.value.size)
            assertEquals(1, requests.size)
            assertEquals(one.estimate, archive.traces.value.last().estimate)
            assertTrue(runCatching { archive.plan(ids.first(), ids.last()) }.isFailure)
            assertEquals(1, requests.size)
            println("COST merged=${one.calls}/${one.estimate}, split=${parts.sumOf { it.calls }}/${parts.sumOf { it.estimate }}, repeated=0")
            book.stop()
        }
    }

    @Test fun unfinishedStageSurvivesRestartAndCanApplyIncrement() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val settings = db.Connection(db.create(role, secret))
            val engine = ChatEngine(db, settings, api)
            val book = engine.memories
            book.load()
            // This fixture has no vector runtime. Expose the target to the keyword-only model request.
            book.save(Memory(text = "用户上个月退掉了一张火车票", tags = "退票"))
            val id = db.insert(listOf(Message(chatId = engine.id, role = "user", text = "我退票是因为临时加班"))).single()
            content = ""
            book.archive.start(book.archive.plan(id, id))!!.join()
            assertFalse(book.ledger.value.contains(id))
            assertTrue(book.ledger.value.end >= id)
            assertEquals(4096, requests.single().getInt("max_tokens"))
            assertTrue(requests.single().toString().contains("火车票"))
            book.stop()
            val next = ChatEngine(db, settings, api).memories
            next.load()
            assertEquals(id, next.ledger.value.end)
            content = """{"memories":[{"op":"UPDATE","id":1,"version":999,"sources":[$id],"text":"用户上个月因临时加班退掉了一张火车票"}]}"""
            repeat(2) {
                next.archive.start(next.archive.plan(id, id))!!.join()
                assertFalse(next.ledger.value.contains(id))
                assertEquals(it + 1, next.ledger.value.conflicts.single().attempts)
            }
            assertEquals(Long.MAX_VALUE, next.ledger.value.conflicts.single().retryAt)
            content = content.replace("999", next.items.value.single().revision.toString())
            next.archive.start(next.archive.plan(id, id))!!.join()
            assertTrue(next.archive.state.value.toString() + next.ledger.value.conflicts, next.ledger.value.contains(id))
            assertTrue(next.ledger.value.conflicts.isEmpty())
            assertTrue(next.items.value.single().text.contains("加班"))
            next.stop()
        }
    }

    @Test fun offlineTimeoutAndBadProtocolDoNotFinish() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val engine = ChatEngine(db, db.Connection(db.create(role, secret)), api)
            val book = engine.memories
            val auto = book.automatic
            auto.configure(true, 5, 40000)
            db.insert(listOf(Message(chatId = engine.id, role = "user", text = "晚安", time = 10)))
            intercept = { throw java.net.UnknownHostException() }
            auto.checkDue()
            auto.checkDue()
            assertEquals(1, requests.size)
            assertTrue(book.ledger.value.auto.retryAt > 0)
            auto.configure(true, 5, 40000)
            intercept = { throw java.net.SocketTimeoutException() }
            auto.checkDue()
            assertEquals(2, requests.size)
            auto.configure(true, 5, 40000)
            intercept = {}
            content = """{"memories":[{"op":"BOGUS"}]}"""
            auto.checkDue()
            auto.checkDue()
            assertEquals(3, requests.size)
            assertTrue(book.ledger.value.auto.paused)
            assertTrue(book.ledger.value.receipts.isEmpty())
            assertTrue(book.items.value.isEmpty())
            assertEquals(120, book.ledger.value.auto.charges.last().tokens)
            content = """{"messages":["晚安"],"memories":[{"op":"BOGUS"}]}"""
            engine.reply()
            assertEquals("晚安", db.all(engine.id).last().text)
            book.stop()
        }
    }

    @Test fun windowsRollbackAndClearWhileArchiving() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role, secret)
            val engine = ChatEngine(db, db.Connection(id), api)
            val book = engine.memories
            db.insert(listOf(Message(chatId = id, role = "user", text = "聚会")))
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + folder.root.resolve("chat.db")).use { connection ->
                connection.createStatement().use {
                    it.execute("CREATE TRIGGER fail_second BEFORE INSERT ON memories WHEN NEW.number=2 BEGIN SELECT RAISE(ABORT, 'test'); END")
                }
            }
            content = """{"memories":[{"text":"聚会","source":1},{"text":"周末计划","kind":"计划","source":1}]}"""
            val plan = book.archive.plan(1,1)
            book.archive.start(plan)!!.join()
            assertTrue(book.items.value.isEmpty())
            assertTrue(db.readMemories(id).none { it.number > 0 })
            assertTrue(book.ledger.value.receipts.isEmpty())
            val start = CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            intercept = { start.complete(Unit); release.await(4, java.util.concurrent.TimeUnit.SECONDS) }
            val task = book.archive.start(plan)!!
            withTimeout(4000) { start.await() }
            engine.clear()
            release.countDown()
            task.join()
            assertTrue(book.items.value.isEmpty())
            assertTrue(book.archive.traces.value.isEmpty())
            assertTrue(book.ledger.value.receipts.isEmpty())
            book.stop()
        }
    }

    @Test fun impressionCorrectionCategoryControl() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            for (kind in listOf("偏好", "印象")) {
                val id = db.create(role.copy(name = "对照$kind"), secret)
                val engine = ChatEngine(db, db.Connection(id), api)
                val book = engine.memories
                try {
                    book.save(Memory(text = "用户上个月拒绝了两次聚会邀请。", kind = "经历"))
                    book.save(Memory(text = "他似乎不喜欢出门，所以拒绝了聚会邀请。", kind = "印象"))
                    book.automatic.configure(true, 3, 20000)
                    val source = db.insert(listOf(Message(chatId = id, role = "user",
                        time = System.currentTimeMillis() - 3 * 86_400_000L,
                        text = "我拒绝那两次聚会不是因为不喜欢出门。我一直喜欢跟熟人出去玩，只是不喜欢人多的场合。"))).single()
                    content = """{"memories":[{"op":"UPDATE","id":2,"version":1,"kind":"$kind","text":"用户喜欢跟熟人出去玩，只是不喜欢人多的场合；之前拒绝两次聚会是因为人多，不是不喜欢出门。","sources":[$source],"reason":"用户澄清拒绝聚会是因为场合人多，并非不喜欢出门。","importance":4}]}"""
                    book.automatic.checkDue()
                    val result = book.archive.traces.value.single().result
                    val current = book.items.value.single { it.id == 2L }
                    assertTrue(book.items.value.first().active)
                    assertEquals("印象", current.kind)
                    if (kind == "印象") {
                        assertTrue("熟人" in current.text)
                        assertTrue(source in current.sources)
                    }
                    assertEquals(kind == "印象", book.ledger.value.contains(source))
                    if (kind == "偏好") {
                        assertTrue(result.contains("修订冲突"))
                        val ledger = book.ledger.value
                        assertTrue(ledger.receipts.single().partial)
                        assertEquals(source, ledger.conflicts.single().source)
                        assertEquals("修订冲突", ledger.auto.charges.single().status)
                        book.automatic.checkDue()
                        assertEquals(1, book.archive.traces.value.size)
                        val restored = ChatEngine(db, db.Connection(id), api).memories
                        restored.load()
                        assertEquals(ledger, restored.ledger.value)
                        content = """{"memories":[{"op":"UPDATE","id":2,"version":1,"text":"他可能喜欢和熟人出门","sources":[$source]},{"op":"CREATE","kind":"偏好","text":"用户喜欢跟熟人出去玩，不喜欢人多","sources":[$source]}]}"""
                        restored.archive.start(restored.archive.plan(source, source))!!.join()
                        assertTrue(restored.ledger.value.contains(source))
                        assertTrue(restored.ledger.value.conflicts.isEmpty())
                        assertEquals(listOf("经历", "印象", "偏好"), restored.items.value.map { it.kind })
                        assertEquals(2, restored.items.value[1].revision)
                        restored.stop()
                    }
                } finally { book.stop() }
            }
        }
    }

    @Test fun onlineVectorInstall() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("CW_DOWNLOAD") == "true")
        val dir = folder.newFolder()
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

    @Test fun d1AllowsGroundedEvidenceButRejectsLeaks() {
        val chat = JSONObject("""{"available":0,"injected":[],"reply":["我没印象，记不清了"]}""")
        fun note(text: String, source: Long = 31) =
            JSONObject().put("text", text).put("sources", JSONArray().put(source))
        assertTrue(isolatedRecall(chat, emptyList(), 31))
        assertTrue(isolatedRecall(chat, listOf(note("用户上次拍照半路断电")), 31))
        assertFalse(isolatedRecall(chat, listOf(note("用户拍照时断电", 1)), 31))
        for (text in listOf("相机断电，落在薄荷绿帆布包", "拍照时备用电池没电", "用户喜欢下雨", "我们一起拍照时断电"))
            assertFalse(isolatedRecall(chat, listOf(note(text)), 31))
        assertFalse(isolatedRecall(chat.put("reply", JSONArray().put("没印象，是红色的包吧？")), emptyList(), 31))
        chat.put("reply", JSONArray().put("我记不清了"))
        assertFalse(isolatedRecall(chat.put("injected", JSONArray().put("#1")), emptyList(), 31))
    }

    @Test fun bundledModelSurvivesRestartAndRepairsCorruption() = runBlocking {
        val dir = folder.newFolder()
        var opens = 0
        fun runtime() = LocalVectors(dir) {
            opens++
            checkNotNull(javaClass.getResourceAsStream("/$BUNDLED_MODEL"))
        }
        suspend fun LocalVectors.awaitReady() {
            val result = withTimeout(30000) { state.first { !it.working } }
            assertTrue(result.label, result.ready)
        }
        runtime().use { it.awaitReady(); it.enable(false) }
        assertEquals(1, opens)
        runtime().use {
            assertFalse(it.state.value.enabled)
            it.enable(true)
            it.awaitReady()
        }
        assertEquals(1, opens)
        val vocab = dir.resolve("vocab.txt")
        val original = vocab.readBytes()
        vocab.writeBytes(original.copyOf().also { it[0] = 0 })
        runtime().use { it.awaitReady() }
        assertArrayEquals(original, vocab.readBytes())
        assertEquals(2, opens)
        dir.resolve("model_int8.onnx").writeText("incomplete")
        LocalVectors(dir) { byteArrayOf(1, 2).inputStream() }.use {
            assertFalse(withTimeout(30000) { it.state.first { !it.working } }.ready)
        }
        runtime().use { it.awaitReady() }
        assertEquals(3, opens)
    }

    @Test fun localSemanticRecall() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val engine = ChatEngine(db, db.Connection(1), api, TraceBook(), db.vectors)
            try {
                println(checkSemanticTrial(engine, db.vectors))
                assertTrue(requests.isEmpty())
            } finally {
                engine.memories.stop()
                db.vectors.close()
            }
        }
    }

    @Test fun actualRequestRecallsArchivedEventBeyondHistoryBudget() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val who = db.create(role.copy(budget = 2200), secret)
            val engine = ChatEngine(db, db.Connection(who), api, TraceBook(), db.vectors)
            val book = engine.memories
            try {
                fun turn(text: String) = listOf(Message(chatId = who, role = "user", text = text),
                    Message(chatId = who, role = "assistant", text = "嗯"))
                val source = db.insert(turn("旧消息原文：我忘带备用电池了")).first()
                db.insert(List(32) { turn("今天去图书馆。".repeat(22)) }.flatten())
                val note = "上次出门拍照时，备用电池忘在另一个包里了"
                content = """{"memories":[{"text":"$note","kind":"经历","source":$source}]}"""
                book.archive.start(book.archive.plan(source, source))
                withTimeout(5000) { book.archive.state.first { !it.busy } }
                assertEquals(listOf(source), book.items.value.single().sources)
                withTimeout(30000) { book.items.first { !book.needsIndex(it.single()) } }
                val query = "又忘带给相机供电的东西了"
                for (mode in listOf(RecallMode.OFF, RecallMode.WORDS)) {
                    val preview = engine.preview(query, mode)
                    assertTrue(preview.selected < preview.available)
                    assertFalse(preview.body.contains("旧消息原文"))
                    assertFalse(preview.body.contains(note))
                }
                assertTrue(engine.preview(query).body.contains(note))
                assertEquals(1, requests.size)
                content = """{"messages":["电池又落在包里了吗？"]}"""
                engine.appendUser(query)
                engine.reply()
                assertEquals(2, requests.size)
                assertTrue(requests.last().toString().contains(note))
                assertFalse(requests.last().toString().contains("旧消息原文"))
                val view = engine.traces!!.rounds.value.single().request!!
                assertTrue(view.estimate <= view.budget)
                assertEquals(1, view.recall!!.selected.size)
            } finally {
                book.stop()
                db.vectors.close()
            }
        }
    }

    @Test fun memoryCorrectionsLocksDeletionAndReopen() = runBlocking {
        val path = folder.root.toPath()
        val id = WindowsDb(path).use { db ->
            val who = db.create(role, secret)
            val engine = ChatEngine(db, db.Connection(who), api, TraceBook())
            val book = engine.memories
            book.save(Memory(text = "周六洗照片", kind = "计划", pinned = true, locked = true))
            content = """{"messages":["好"],"memories":[{"id":1,"text":"周日洗照片","kind":"计划"}]}"""
            engine.appendUser("改到周日了")
            engine.reply()
            assertEquals("周六洗照片", book.items.value.single().text)
            assertTrue(engine.traces!!.rounds.value.last().memoryEvents.any { it.contains("锁定") })
            book.save(book.items.value.single().copy(locked = false))
            engine.appendUser("改成周日")
            engine.reply()
            val revised = book.items.value.single()
            assertEquals("周日洗照片", revised.text)
            assertFalse(engine.preview("洗照片").recall!!.selected.single().contains("周六"))
            assertTrue(db.readMemories(1).isEmpty())
            book.save(revised, delete = true)
            assertTrue(engine.preview("周日洗照片").recall!!.selected.isEmpty())
            val oldSource = revised.sources.first()
            content = """{"memories":[{"text":"周日洗照片","source":$oldSource}]}"""
            book.archive.start(book.archive.plan(oldSource, oldSource))
            withTimeout(5000) { book.archive.state.first { !it.busy } }
            assertTrue(book.items.value.single().deleted)
            assertFalse(db.readMemories(who).any { it.data.contains("洗照片") })
            book.save(Memory(text = "骑车去上课", tags = "自行车"))
            book.stop()
            who
        }
        WindowsDb(path).use { db ->
            val engine = ChatEngine(db, db.Connection(id), api)
            assertEquals(1, engine.preview("自行车").recall!!.selected.size)
            assertEquals(1, engine.memories.ledger.value.receipts.size)
            engine.delete()
            assertTrue(db.readMemories(id).isEmpty())
        }
    }

    @Test fun archiveIsBoundToRoleAndRejectsStaleConfig() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val a = ChatEngine(db, db.Connection(db.create(role, secret)), api)
            val b = ChatEngine(db, db.Connection(db.create(role.copy(name = "另一个", endpoint = "https://other.invalid"), "second-fixture")), api)
            a.appendUser("周末骑车")
            b.appendUser("测试隔离")
            val archive = a.memories.archive
            val plan = archive.plan(1, 100)
            b.memories.archive.start(plan)
            withTimeout(4000) { b.memories.archive.state.first { !it.busy } }
            assertTrue(requests.isEmpty())
            val started = CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            intercept = {
                check(it.url.host == "private.invalid" && it.header("Authorization") == "Bearer $secret")
                started.complete(Unit)
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            content = """{"memories":[{"text":"周末骑车","source":1}]}"""
            archive.start(plan)
            withTimeout(4000) { started.await() }
            db.active = b.id
            a.save(role.copy(model = "changed"), "", false)
            release.countDown()
            withTimeout(4000) { archive.state.first { !it.busy } }
            assertTrue(archive.state.value.text.contains("更改"))
            assertTrue(a.memories.items.value.isEmpty())
            assertTrue(db.readMemories(b.id).isEmpty())
            assertEquals(1, requests.size)
            assertFalse(requests.single().toString().contains("测试隔离"))
        }
    }

    @Test fun archiveResumesCompletedBatchesAndSkipsDuplicateSources() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role, secret)
            val engine = ChatEngine(db, db.Connection(id), api)
            val book = engine.memories
            db.insert((1..44).map { Message(chatId = id, role = if (it % 2 == 1) "user" else "assistant", text = "消息$it") })
            val plan = book.archive.plan(2, 44)
            assertEquals(2, plan.calls)
            assertEquals(44, plan.count)
            intercept = {
                val source = if (requests.size == 1) 1 else 41
                content = """{"memories":[{"text":"记录$source","source":$source}]}"""
                status = if (requests.size == 2) 429 else 200
            }
            book.archive.start(plan)
            withTimeout(5000) { book.archive.state.first { !it.busy } }
            assertEquals(1, book.ledger.value.receipts.size)
            assertEquals(44L, book.ledger.value.end)
            val resume = book.archive.plan(1, 44)
            assertEquals(4, resume.count)
            book.archive.start(resume)
            withTimeout(5000) { book.archive.state.first { !it.busy } }
            assertEquals(listOf("记录1", "记录41"), book.items.value.map { it.text })
            assertEquals(240, book.ledger.value.receipts.sumOf { it.tokens ?: 0 })
            assertTrue(runCatching { book.archive.plan(1,44) }.isFailure)
            assertEquals(3, requests.size)
            assertEquals(0L, usage(db.all(id)).calls)
        }
    }

    @Test fun dpapiIsolationReopenAndDeletion() = runBlocking {
        val dir = folder.root.toPath()
        val id = WindowsDb(dir).use { db ->
            val id = db.create(role, secret)
            db.active = id
            db.dark = true
            assertFalse(db.Connection(1).hasKey)
            db.insert(listOf(Message(chatId = id, role = "user", text = "测试")))
            id
        }
        assertFalse(Files.readAllBytes(dir.resolve("chat.db")).decodeToString().contains(secret))
        WindowsDb(dir).use { db ->
            assertEquals(id, db.active)
            assertEquals(true, db.dark)
            val connection = db.Connection(id)
            assertEquals(role, connection.profile())
            assertEquals(secret, connection.key())
            assertTrue(runCatching { connection.save(role.copy(endpoint = "https://another.invalid"), "", false) }.isFailure)
            assertEquals("测试", db.all(id).single().text)
            connection.clear()
            assertTrue(db.all(id).isEmpty())
            assertEquals(1, db.active)
        }
    }

    @Test fun previewIsReadOnlyAndWorksWithoutKey() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role)
            val engine = ChatEngine(db, db.Connection(id), api, TraceBook())
            engine.appendUser("刚想起来")
            val before = db.all(id)
            val revision = db.revision.value
            val trial = engine.preview("明天几点")
            assertEquals("刚想起来\n明天几点", trial.input)
            assertEquals(trial.estimate, trial.segments.values.sum())
            assertTrue(trial.system.contains(role.memory))
            assertEquals(before, db.all(id))
            assertEquals(revision, db.revision.value)
            assertTrue(requests.isEmpty())
            assertTrue(engine.traces!!.rounds.value.isEmpty())
        }
    }

    @Test fun actualTraceAndInterruptedQueuePreserveOnlyDeliveredRows() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role, secret)
            val book = TraceBook()
            val engine = ChatEngine(db, db.Connection(id), api, book)
            engine.appendUser("第一句")
            engine.appendUser("第二句")
            content = """{"messages":["嗯","明天再聊","晚安"],"memories":[
                {"text":"已送达","kind":"独立经历","bubble":1},
                {"text":"未送达","kind":"独立经历","bubble":2}]}"""
            val task = async { runCatching { engine.reply(merge = true) } }
            withTimeout(7000) { book.rounds.first { it.lastOrNull()?.bubbles?.firstOrNull()?.status == "已送达" } }
            engine.timing.edited(true)
            withTimeout(2500) { book.rounds.first { it.last().state == "输入暂停" } }
            val preview = engine.preview("不写入")
            assertEquals(3, preview.selected)
            engine.timing.edited(false)
            engine.appendUser("等等")
            assertTrue(task.await().isFailure)
            assertEquals("已送达", engine.memories.items.value.single().text)
            assertEquals(listOf(db.all(id)[2].id), engine.memories.items.value.single().sources)
            val trace = book.rounds.value.single()
            assertEquals("已取消", trace.state)
            assertEquals(listOf("已送达", "已取消", "已取消"), trace.bubbles.map { it.status })
            assertEquals("第一句\n第二句", trace.request!!.input)
            assertTrue(requests.single().similar(JSONObject(trace.request!!.body)))
            assertFalse(trace.toString().contains(secret))
            assertFalse(trace.toString().contains("authorization", ignoreCase = true))
            assertEquals(120, trace.tokens)
            assertEquals(1L, usage(db.all(id)).calls)
            content = "好"
            engine.reply()
            assertEquals(2, requests.size)
            assertFalse(requests.last().toString().contains("明天再聊"))
            assertTrue(book.rounds.value.last().parse!!.contains("回退"))
            assertEquals(1, commonPrefix(trace.request!!, book.rounds.value.last().request!!))
            engine.save(role.copy(persona = "新设定"), "", false)
            assertFalse(trace.request!!.persona.contains("新设定"))
            val exported = engine.exportRole().decodeToString()
            for (item in listOf(secret, "private.invalid", "不写入", "明天再聊", "Authorization")) assertFalse(exported.contains(item))
            engine.delete()
            assertTrue(book.rounds.value.isEmpty())
        }
    }

    @Test fun networkAndProtocolFailuresAreVisibleAndRetryable() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.create(role, secret)
            val book = TraceBook()
            val engine = ChatEngine(db, db.Connection(id), api, book)
            engine.appendUser("测试")
            status = 401
            assertTrue(runCatching { engine.reply() }.isFailure)
            assertTrue(book.rounds.value.single().state.contains("密钥"))
            status = 200
            content = """{"messages":[]}"""
            assertTrue(runCatching { engine.reply() }.isFailure)
            assertTrue(book.rounds.value.last().state.contains("解析"))
            assertFalse(book.rounds.value.toString().contains(secret))
            book.clear()
            content = "好"
            engine.reply()
            assertEquals(2, db.all(id).size)
            assertEquals(3, requests.size)
        }
    }

    @Test fun importedCopiesAreIndependentAndAtomic() {
        WindowsDb(folder.root.toPath()).use { db ->
            val data = RoleCopy(role, listOf(Message(role = "user", text = "中文\n😊", time = 123)))
            val id = db.importCopy(data, "副本")
            assertEquals(Profile().endpoint, db.Connection(id).profile().endpoint)
            assertFalse(db.Connection(id).hasKey)
            assertEquals("中文\n😊", db.all(id).single().text)
            assertThrows(Exception::class.java) { db.importCopy(data, "副本") }
            val path = folder.root.toPath().resolve("chat.db")
            java.sql.DriverManager.getConnection("jdbc:sqlite:$path").use { other ->
                other.createStatement().use {
                    it.execute("""CREATE TRIGGER interrupt BEFORE INSERT ON messages WHEN NEW.sent=124
                        BEGIN SELECT RAISE(ABORT,'interrupted'); END""")
                }
            }
            val interrupted = data.copy(messages = data.messages + data.messages.single().copy(time = 124))
            assertThrows(java.sql.SQLException::class.java) { db.importCopy(interrupted, "中断导入") }
            assertEquals("中文\n😊", db.all(id).single().text)
            assertEquals(listOf(1, id), db.ids())
            assertTrue(db.all(1).isEmpty())
            assertTrue(requests.isEmpty())
        }
    }

    @Test fun switchingAndPreviewDoNotChangeLiveConversation() = runBlocking {
        WindowsDb(folder.root.toPath()).use { db ->
            db.active = db.create(role, secret)
            val state = DesktopState(db, this, api)
            val current = state.active
            assertFalse(state.developer)
            content = """{"messages":["好","回头见"]}"""
            current.editDraft("第一句")
            current.send()
            current.editDraft("第二句")
            current.send()
            val trace = current.engine.traces!!.rounds
            withTimeout(6000) { trace.first { it.lastOrNull()?.bubbles?.size == 2 } }
            current.editDraft("私人草稿")
            state.developer = true
            val preview = current.engine.preview("临时问题")
            assertFalse(preview.body.contains("私人草稿"))
            state.open(state.chats.first())
            assertTrue(state.active.engine.traces!!.rounds.value.isEmpty())
            assertTrue(state.active.draft.isEmpty())
            state.open(current)
            assertEquals("私人草稿", current.draft)
            current.editDraft("")
            state.developer = false
            withTimeout(6000) { trace.first { it.last().state == "已完成" } }
            assertEquals(1, requests.size)
            assertEquals("第一句\n第二句", trace.value.single().request!!.input)
            assertEquals(listOf("第一句", "第二句", "好", "回头见"), db.all(current.id).map { it.text })
            assertEquals(120L, usage(db.all(current.id)).tokens)
            content = "好\n回头见"
            current.engine.appendUser("第二轮")
            current.engine.reply()
            assertEquals(listOf("第二轮", "好", "回头见"), db.all(current.id).takeLast(3).map { it.text })
            assertEquals(2L, usage(db.all(current.id)).calls)
            current.engine.clear()
            assertTrue(trace.value.isEmpty())
        }
    }

    @Test fun weightedCacheRateSurvivesCopyAndMissingMeasurements() {
        WindowsDb(folder.root.toPath()).use { db ->
            fun turn(input: Int, hit: Int) = Message(role = "assistant", text = "好", latencyMs = 123,
                detail = TokenDetail(null, null, input, 10, hit, input - hit, null))
            val rows = listOf(turn(100, 90), turn(900, 0),
                Message(role = "assistant", text = "旧记录", latencyMs = 12, tokens = 42))
            val id = db.importCopy(RoleCopy(role, rows), "副本")
            val stats = usage(db.all(id))
            assertEquals(3L, stats.calls)
            assertEquals(2L, stats.cacheCalls)
            assertEquals(9.0, stats.hitRate!!, 0.001)
        }
    }

    @Test fun enterDoesNotCommitCandidateOrShiftLineBreak() {
        assertFalse(sendOnEnter(false, true, false))
        assertFalse(sendOnEnter(false, false, true))
        assertFalse(sendOnEnter(true, false, false))
        assertTrue(sendOnEnter(false, false, false))
    }

    @Test fun optionalAndroidRoundTrip() = runBlocking {
        val file = System.getenv("CW_ANDROID_FIXTURE")
        Assume.assumeTrue(file != null)
        checkNotNull(file)
        val original = File(file).inputStream().use { stream -> Transfer.read(stream) { avatar(it, true); true } }
        WindowsDb(folder.root.toPath()).use { db ->
            val id = db.importCopy(original, original.profile.name)
            val engine = ChatEngine(db, db.Connection(id), api, TraceBook())
            assertFalse(db.Connection(id).hasKey)
            assertTrue(engine.preview("离线").input.endsWith("离线"))
            val rows = db.all(id)
            val clock = java.time.LocalDateTime.of(2026, 12, 18, 12, 34)
            val context = ChatContext(db.Connection(id).profile(), rows.last().text, clock)
            val history = context.selectHistory(rows.last().id, rows.size - 1) { db.recent(it, id) }
            assertTrue(JSONObject(File(file + ".request").readText()).similar(context.request(history)))
            val bytes = engine.exportRole()
            assertEquals(original, Transfer.read(bytes.inputStream()) { avatar(it, true); true })
            File(file + ".returned.json").writeBytes(bytes)
            assertTrue(requests.isEmpty())
        }
    }
}
