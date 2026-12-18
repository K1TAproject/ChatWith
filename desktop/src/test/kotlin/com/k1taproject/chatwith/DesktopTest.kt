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
    private val api = ChatApi(OkHttpClient.Builder().addInterceptor { chain ->
        val buffer = Buffer()
        chain.request().body!!.writeTo(buffer)
        requests.add(JSONObject(buffer.readUtf8()))
        val usage = JSONObject("""{"total_tokens":120,"prompt_tokens":100,"completion_tokens":20,
            "prompt_cache_hit_tokens":90,"prompt_cache_miss_tokens":10}""")
        val payload = JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
            JSONObject().put("content", content)))).put("usage", usage).put("authorization", "Bearer $secret")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("mock")
            .body(payload.toString().toResponseBody()).build()
    }.build())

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
            val task = async { runCatching { engine.reply(merge = true) } }
            withTimeout(7000) { book.rounds.first { it.lastOrNull()?.bubbles?.firstOrNull()?.status == "已送达" } }
            engine.timing.edited(true)
            withTimeout(2500) { book.rounds.first { it.last().state == "输入暂停" } }
            val preview = engine.preview("不写入")
            assertEquals(3, preview.selected)
            engine.timing.edited(false)
            engine.appendUser("等等")
            assertTrue(task.await().isFailure)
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
