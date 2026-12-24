package com.k1taproject.chatwith

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Keep emphatic punctuation together. A quoted passage is one unit even across lines.
private val breaks = Regex("""“[^”]*”|"[^"]*"|(?i:https?://)[a-zA-Z0-9._~:/?#@!$&'()*+,=%-]+|\d{1,2}[:：]\d{2}(?:[:：]\d{2})?|\d{1,3}(?:[,，]\d{3})+(?:\.\d+)?|[，,。；;：:\r\n]+|[！？!?…]+|\.{2,}|(?<![a-zA-Z0-9])\.|\.(?![a-zA-Z0-9])""")
private val periods = Regex("""。|(?<![.a-zA-Z0-9])\.(?!\.)|(?<!\.)\.(?![.a-zA-Z0-9])""")

internal fun replyBubbles(text: String): List<String> = buildList {
    var start = 0
    for (match in breaks.findAll(text)) {
        val mark = match.value.first()
        if (mark.isDigit() || mark in "hH" || mark == '“' || mark == '"') continue
        val end = match.range.last + 1
        val keep = mark in "！？!?…" || (mark == '.' && match.value.length > 1)
        val part = text.substring(start, if (keep) end else match.range.first).replace(periods, "").trim()
        if (part.isNotEmpty()) add(part)
        start = end
    }
    val tail = text.substring(start).replace(periods, "").trim()
    if (tail.isNotEmpty()) add(tail)
    // Join tiny clauses in a long explanation, without crossing original delivery boundaries.
    if (size > 6 && text.length >= 60) {
        for (i in lastIndex downTo 1) {
            if (this[i - 1].length <= 3 && this[i - 1].last() !in "？！?!…" && this[i].length < 30) {
                this[i - 1] = this[i - 1] + "，" + removeAt(i)
            }
        }
    }
}

open class ChatEngine(private val dao: History, private val settings: RoleSettings, private val api: ChatApi,
    val traces: TraceBook? = null, vectors: LocalVectors? = null) {
    val id = settings.id
    private val lock = Mutex()
    private val replies = Mutex()
    private var deleted = false
    private var activeReply: Job? = null
    val timing = ReplyTiming()
    val memories = MemoryBook(dao, settings, api, vectors, lock)

    suspend fun exportRole(): ByteArray = withContext(Dispatchers.IO) {
        val (copy, secret) = lock.withLock {
            check(!deleted)
            val all = mutableListOf<Message>()
            var before = Long.MAX_VALUE
            while (true) {
                val page = dao.recent(before, id)
                if (page.isEmpty()) break
                all.addAll(page)
                before = page.last().id
            }
            RoleCopy(settings.profile(), all.asReversed()) to if (settings.hasKey) settings.key() else ""
        }
        Transfer.encode(copy, secret)
    }

    private suspend fun assemble(profile: Profile, pending: List<Message>, key: String,
        extra: String? = null, mode: RecallMode = RecallMode.HYBRID): Prepared {
        val before = pending.firstOrNull()?.id ?: Long.MAX_VALUE
        val count = dao.countBefore(before, id)
        val lines = pending.map { it.text } + listOfNotNull(extra)
        val input = lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
        val firstPage = if (count > 0) dao.recent(before, id) else emptyList()
        val clock = java.time.ZonedDateTime.now()
        fun build(recall: Recall? = null) = ChatContext(profile, input, clock.toLocalDateTime(),
            recall?.block.orEmpty(), recall?.view, firstPage.firstOrNull(), pending, clock.zone)
        val base = build()
        val recent = if (count > 0 && needsTopic(input.orEmpty()))
            conversationTopic(firstPage, id) else ""
        val recall = memories.recall(input.orEmpty(), recent, mode, base.spare, key)
        val context = build(recall)
        val history = context.selectHistory(before, count) { if (it == before) firstPage else dao.recent(it, id) }
        return Prepared(context, history, count, recall)
    }

    private data class Prepared(val context: ChatContext, val history: List<Message>, val count: Int, val recall: Recall) {
        fun view(key: String) = context.view(history, count, key)
    }

    suspend fun preview(text: String, mode: RecallMode = RecallMode.HYBRID): RequestView = withContext(Dispatchers.IO) {
        memories.load()
        lock.withLock {
            check(!deleted)
            val key = if (settings.hasKey) settings.key() else ""
            assemble(settings.profile(), dao.unanswered(id), key, text, mode).view(key)
        }
    }

    suspend fun appendUser(input: String) = lock.withLock {
        check(!deleted)
        activeReply?.cancel()
        dao.insert(listOf(Message(role = "user", text = input, chatId = id)))
        memories.automatic.wake()
        Unit
    }

    suspend fun reply(probeVersion: Long? = null, merge: Boolean = false) {
        if (probeVersion == null) replies.lock()
        else if (!replies.tryLock()) throw ChatError("正在对话，已跳过主动测试")
        try {
            memories.automatic.chatting = true
            withContext(Dispatchers.IO) { generateAndDeliver(probeVersion, merge) }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw ChatError("用户发来了新消息，已停止旧回复")
        } finally {
            memories.automatic.chatting = false
            memories.automatic.wake()
            replies.unlock()
        }
    }

    private suspend fun generateAndDeliver(probeVersion: Long?, merge: Boolean) {
        val profile: Profile
        val key: String
        val version: Long
        val pending: List<Message>
        var lastId: Long?
        lock.withLock {
            check(!deleted)
            version = settings.version
            if (probeVersion != null && probeVersion != version)
                throw ChatError("配置已更改，请重新安排测试")
            pending = dao.unanswered(id)
            if (probeVersion != null && pending.isNotEmpty())
                throw ChatError("还有消息等待回复，已跳过主动测试")
            if (probeVersion == null && pending.isEmpty()) return
            lastId = pending.lastOrNull()?.id ?: dao.lastId(id)
            profile = settings.profile()
            key = settings.key()
            activeReply = currentCoroutineContext().job
        }

        // Network I/O must not block another user message.
        if (merge) timing.awaitRequest()
        val capture = traces?.start()
        try {
            memories.load()
            val manual = memories.manualVersion
            val ready = assemble(profile, pending, key)
            currentCoroutineContext().ensureActive()
            if (version != settings.version) throw ChatError("配置已更改，请重试")
            capture?.sent(ready.view(key))
            val answer = api.reply(profile, key, ready.history, ready.context, capture)
            val ops = operations(answer.memoryResponse, key) { capture?.memories(listOf(it)) }
            val used = usedIds(answer.memoryResponse, ready.recall.picked)
            val sentText = StringBuilder()
            if (ops.isNotEmpty()) capture?.memories(listOf("模型返回 ${ops.size} 项 · 按气泡送达确认"))
            // Commit a model bubble's memory only after all of its visible parts arrive.
            val messages = mutableListOf<String>()
            val completed = mutableMapOf<Int, Int>()
            answer.messages.forEachIndexed { original, text ->
                if (messages.addAll(replyBubbles(text))) completed[messages.lastIndex] = original + 1
            }
            if (messages.isEmpty()) throw ChatError("没有收到可显示的回复")
            val rawDelays = messages.mapIndexed { i, text -> typingDelay(text, if (i == 0) answer.latencyMs else 0) }
            val total = rawDelays.drop(1).sum()
            val delays = if (messages.size <= 6 || total <= 12_000L) rawDelays
                else rawDelays.mapIndexed { i, delay -> if (i == 0) delay else maxOf(300L, delay * 12_000 / total) }
            capture?.enqueue(answer, messages.mapIndexed { i, text -> Bubble(text.redact(key), delays[i]) })
            for ((index, text) in messages.withIndex()) {
                val first = index == 0
                timing.awaitDelivery(delays[index]) { paused ->
                    capture?.step(index, if (paused) "输入暂停" else "等待发送")
                }
                lock.withLock {
                    currentCoroutineContext().ensureActive()
                    if (version != settings.version || dao.lastId(id) != lastId)
                        throw ChatError("对话已更新，已丢弃过时回复")
                    val message = Message(role = "assistant", text = text, chatId = id,
                        detail = answer.detail.takeIf { first }, tokens = answer.tokens.takeIf { first },
                        latencyMs = answer.latencyMs.takeIf { first })
                    lastId = dao.insert(listOf(message)).single()
                    sentText.append(text)
                    memories.automatic.wake()
                    capture?.step(index, "已送达")
                    val due = ops.filter { it.bubble == completed[index] || (first && it.bubble == 0) }
                    if (due.isNotEmpty() || ready.recall.picked.isNotEmpty()) {
                        try {
                            val changes = memories.prepare(due, ready.recall.picked, pending, false,
                                message.copy(id = lastId!!), manual, sentText.toString(), used)
                            memories.commit(changes.rows)
                            capture?.memories(changes.events.map { it.redact(key) })
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { capture?.memories(listOf("记忆写入失败，已保留聊天")) }
                    }
                }
            }
            capture?.end("已完成")
        } catch (e: CancellationException) {
            capture?.end("已取消")
            throw e
        } catch (e: Exception) {
            capture?.end((e as? ChatError)?.message ?: "请求或写入失败")
            throw e
        }
    }

    suspend fun save(profile: Profile, newKey: String, removeKey: Boolean) = withContext(Dispatchers.IO) {
        memories.load()
        lock.withLock {
            check(!deleted)
            val old = settings.profile()
            val version = settings.version
            settings.save(profile, newKey, removeKey)
            val ledger = memories.ledger.value
            val auto = ledger.auto
            if (auto.enabled && auto.connection == version && settings.version != version &&
                old.model == profile.model && old.endpoint == profile.endpoint && newKey.isEmpty() && !removeKey)
                memories.commit(emptyList(), ledger.copy(auto = auto.copy(connection = settings.version)))
        }
        memories.automatic.wake()
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        lock.withLock {
            activeReply?.cancel()
            memories.reset(true)
            dao.clear(id)
            settings.clear()
            traces?.clear()
            deleted = true
        }
    }

    suspend fun clear() {
        memories.load()
        lock.withLock {
            activeReply?.cancel()
            memories.reset(false)
            dao.clear(id)
            traces?.clear()
        }
        memories.automatic.wake()
    }
}
