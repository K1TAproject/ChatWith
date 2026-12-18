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

open class ChatEngine(private val dao: History, private val settings: RoleSettings, private val api: ChatApi, val traces: TraceBook? = null) {
    val id = settings.id
    private val lock = Mutex()
    private val replies = Mutex()
    private var deleted = false
    private var activeReply: Job? = null
    val timing = ReplyTiming()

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

    private suspend fun assemble(profile: Profile, pending: List<Message>, extra: String? = null): Prepared {
        val before = pending.firstOrNull()?.id ?: Long.MAX_VALUE
        val count = dao.countBefore(before, id)
        val lines = pending.map { it.text } + listOfNotNull(extra)
        val context = ChatContext(profile, lines.takeIf { it.isNotEmpty() }?.joinToString("\n"))
        val history = context.selectHistory(before, count) { dao.recent(it, id) }
        return Prepared(context, history, count)
    }

    private data class Prepared(val context: ChatContext, val history: List<Message>, val count: Int) {
        fun view(key: String) = context.view(history, count, key)
    }

    suspend fun preview(text: String): RequestView = withContext(Dispatchers.IO) {
        lock.withLock {
            check(!deleted)
            val key = if (settings.hasKey) settings.key() else ""
            assemble(settings.profile(), dao.unanswered(id), text).view(key)
        }
    }

    suspend fun appendUser(input: String) = lock.withLock {
        check(!deleted)
        activeReply?.cancel()
        dao.insert(listOf(Message(role = "user", text = input, chatId = id)))
        Unit
    }

    suspend fun reply(probeVersion: Long? = null, merge: Boolean = false) {
        if (probeVersion == null) replies.lock()
        else if (!replies.tryLock()) throw ChatError("正在对话，已跳过主动测试")
        try {
            withContext(Dispatchers.IO) { generateAndDeliver(probeVersion, merge) }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw ChatError("用户发来了新消息，已停止旧回复")
        } finally {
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
            val ready = assemble(profile, pending)
            currentCoroutineContext().ensureActive()
            if (version != settings.version) throw ChatError("配置已更改，请重试")
            capture?.sent(ready.view(key))
            val answer = api.reply(profile, key, ready.history, ready.context, capture)
            val delays = answer.messages.mapIndexed { i, text -> typingDelay(text, if (i == 0) answer.latencyMs else 0) }
            capture?.enqueue(answer, answer.messages.mapIndexed { i, text -> Bubble(text.redact(key), delays[i]) })
            for ((index, text) in answer.messages.withIndex()) {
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
                    capture?.step(index, "已送达")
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
        lock.withLock { settings.save(profile, newKey, removeKey) }
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        lock.withLock {
            activeReply?.cancel()
            dao.clear(id)
            settings.clear()
            traces?.clear()
            deleted = true
        }
    }

    suspend fun clear() = lock.withLock {
        activeReply?.cancel()
        dao.clear(id)
        traces?.clear()
    }
}
