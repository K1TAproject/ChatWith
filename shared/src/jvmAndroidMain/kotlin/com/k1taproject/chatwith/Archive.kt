package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

class ArchivePlan internal constructor(
    internal val owner: MemoryBook, internal val version: Long, internal val epoch: Long, internal val batches: List<List<Message>>,
    val estimate: Int, val profile: Profile, val price: String
) {
    val count = batches.sumOf { it.size }
    val calls = batches.size
    val first = batches.first().first()
    val last = batches.last().last()
}

data class ArchiveStatus(val text: String = "", val busy: Boolean = false, val events: List<String> = emptyList())

class Archive internal constructor(private val book: MemoryBook) {
    private val progress = MutableStateFlow(ArchiveStatus())
    val state = progress.asStateFlow()
    private var job: Job? = null

    private fun body(p: Profile, batch: List<Message>, notes: List<Memory>): Pair<JSONObject, Int> {
        val instruction = """整理你（${p.name}）的聊天记录，保留有意义的生活细节。只返回 {"memories":[]}，每条必须用 source 填本批一条对应原消息的整数编号。区分用户自述和角色说过的话。$MEMORY_RULE"""
        val content = JSONObject().put("已有记忆", JSONArray().apply {
            for (n in notes) put(JSONObject().put("id", n.id).put("kind", n.kind).put("text", n.text))
        }).put("聊天", JSONArray().apply {
            for (m in batch) put(JSONObject().put("source", m.id).put("role", m.role)
                .put("date", java.time.Instant.ofEpochMilli(m.time).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString())
                .put("text", m.text))
        }).toString()
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", instruction))
            .put(JSONObject().put("role", "user").put("content", content))
        return JSONObject().put("model", p.model).put("messages", messages) to
            (messageTokens(instruction) + messageTokens(content) + 3)
    }

    suspend fun plan(firstId: Long, lastId: Long): ArchivePlan = withContext(Dispatchers.IO) {
        book.load()
        val version = book.role.version
        val epoch = book.epoch
        val p = book.role.profile()
        val ledger = book.ledger.value
        val turns = mutableListOf<MutableList<Message>>()
        for (m in book.messages()) {
            val last = turns.lastOrNull()
            if (last == null || (m.role == "user" && last.last().role == "assistant") ||
                (m.role == "assistant" && m.latencyMs != null && last.last().role == "assistant"))
                turns.add(mutableListOf())
            turns.last().add(m)
        }
        val batches = mutableListOf<List<Message>>()
        var group = mutableListOf<Message>()
        var estimate = 0
        fun finish() {
            if (group.isEmpty()) return
            batches.add(group)
            estimate += body(p, group, emptyList()).second
            group = mutableListOf()
        }
        for (turn in turns) {
            if (turn.none { it.id in firstId..lastId } || turn.all { ledger.contains(it.id) }) {
                finish()
                continue
            }
            val pending = turn.filterNot { ledger.contains(it.id) }
            if (group.isNotEmpty() && (group.size + pending.size > 40 ||
                    body(p, group + pending, emptyList()).second > minOf(4000, p.budget))) finish()
            if (body(p, pending, emptyList()).second > p.budget)
                throw ChatError("单轮超出输入预算，请先提高预算")
            group.addAll(pending)
        }
        finish()
        if (batches.isEmpty()) throw ChatError("所选范围没有未整理的消息")
        val rate = when (p.deepSeekModel()) { "flash" -> 1.0; "pro" -> 4.5; else -> null }
        val price = rate?.let { "按未命中估算基础输入 ¥%.5f～%.5f".format(estimate * it / 1e6, estimate * it * 2 / 1e6) }
            ?: "未配置适用费率，费用以服务商为准"
        ArchivePlan(book, version, epoch, batches, estimate, p, price)
    }

    private fun validate(plan: ArchivePlan) {
        if (plan.owner !== book || !book.scope.isActive || book.role.version != plan.version || book.epoch != plan.epoch)
            throw ChatError("角色配置或记录已更改，请重新确认整理范围")
    }

    @Synchronized fun start(plan: ArchivePlan) {
        if (job?.isCompleted == false) return
        progress.value = ArchiveStatus("准备整理…", true)
        job = book.scope.launch {
            try {
                book.gate.withLock {
                    validate(plan)
                    if (!book.role.hasKey) throw ChatError("请先配置本角色的 API Key")
                    if (plan.batches.flatten().any { book.ledger.value.contains(it.id) })
                        throw ChatError("整理范围已变化，请重新预估")
                    book.commit(emptyList(), book.ledger.value.copy(start = plan.first.id, end = plan.last.id))
                }
                var written = 0
                for ((i, batch) in plan.batches.withIndex()) {
                    ensureActive()
                    progress.value = progress.value.copy(text = "整理第 ${i+1} / ${plan.calls} 批")
                    val key = book.gate.withLock {
                        validate(plan)
                        book.role.key()
                    }
                    val refs = book.recall(batch.joinToString(" ") { it.text }, "", RecallMode.WORDS,
                        plan.profile.budget - body(plan.profile, batch, emptyList()).second, key).picked.toMutableList()
                    var request = body(plan.profile, batch, refs)
                    while (request.second > plan.profile.budget && refs.isNotEmpty()) {
                        refs.removeAt(refs.lastIndex)
                        request = body(plan.profile, batch, refs)
                    }
                    validate(plan)
                    val response = book.api.request(plan.profile, key, request.first, request.second)
                    val ops = operations(response.memoryResponse, key, strict = true)
                    book.gate.withLock {
                        ensureActive()
                        validate(plan)
                        val changes = book.prepare(ops, refs, batch, archive = true)
                        val d = response.detail
                        val receipt = BatchReceipt(batch.first().id, batch.last().id, response.tokens,
                            d.inputTokens, d.outputTokens, response.latencyMs, d.offPeakYuan, changes.rows.size)
                        val old = book.ledger.value
                        val remaining = i < plan.batches.lastIndex
                        book.commit(changes.rows, Ledger(old.receipts + receipt,
                            if (remaining) plan.first.id else 0, if (remaining) plan.last.id else 0))
                        written += changes.rows.size
                        progress.value = progress.value.copy(events = changes.events.map { it.redact(key) })
                    }
                }
                progress.value = progress.value.copy(text = "整理完成 · 写入 $written 条", busy = false)
            } catch (_: CancellationException) {
                progress.value = progress.value.copy(text = "已暂停 · 保留完成的批次", busy = false)
            } catch (e: Exception) {
                progress.value = progress.value.copy(text = (e as? ChatError)?.message ?: "整理失败，可继续未完成批次", busy = false)
            }
        }
    }
    fun clearEvents() { progress.update { it.copy(events = emptyList()) } }
    fun cancel() { job?.cancel() }
}
