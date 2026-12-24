package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock

class ArchivePlan internal constructor(
    internal val owner: MemoryBook, internal val version: Long, internal val epoch: Long,
    internal val batches: List<Window>, val estimate: Int, val profile: Profile,
    val price: String, val skipped: Int, val trigger: String
) {
    val count = batches.sumOf { it.batch.size }
    val calls = batches.size
    val first = batches.first().batch.first()
    val last = batches.last().batch.last()
    val automatic get() = trigger != "手动整理"
}

data class ArchiveStatus(val text: String = "", val busy: Boolean = false, val events: List<String> = emptyList())

class Archive internal constructor(private val book: MemoryBook) {
    private val progress = MutableStateFlow(ArchiveStatus())
    val state = progress.asStateFlow()
    private val history = MutableStateFlow<List<StageTrace>>(emptyList())
    val traces = history.asStateFlow()
    @Volatile private var generation = 0L
    @Volatile private var job: Job? = null
    private var autoRunning = false

    suspend fun plan(firstId: Long, lastId: Long): ArchivePlan =
        buildPlan(firstId, lastId, "手动整理")

    internal suspend fun buildPlan(firstId: Long, lastId: Long, trigger: String): ArchivePlan = withContext(Dispatchers.IO) {
        book.load()
        val version = book.role.version
        val epoch = book.epoch
        val p = book.role.profile()
        val ledger = book.ledger.value
        val automatic = trigger != "手动整理"
        val now = book.automatic.clock().toInstant().toEpochMilli()
        val all = book.messages(if (automatic) ledger.auto.anchor else 0)
        val turns = mutableListOf<MutableList<Message>>()
        for (m in all) {
            val last = turns.lastOrNull()
            if (last == null || (m.role == "user" && last.last().role == "assistant") ||
                (m.role == "assistant" && m.latencyMs != null && last.last().role == "assistant"))
                turns.add(mutableListOf())
            turns.last().add(m)
        }
        val windows = mutableListOf<Window>()
        var group = mutableListOf<Message>()
        var skipped = 0
        fun finish() {
            if (group.isEmpty()) return
            val index = all.binarySearchBy(group.first().id) { it.id }
            var size = 0
            val context = all.subList(maxOf(0, index - 6), index).takeLastWhile {
                size += messageTokens(it.text)
                size <= 320 && (!automatic || it.id > ledger.auto.anchor)
            }
            windows.add(Window(group, context))
            group = mutableListOf()
        }
        for (turn in turns) {
            if (turn.none { it.id in firstId..lastId }) continue
            val pending = turn.filter { m ->
                (!automatic || (m.id in firstId..lastId && ledger.retryAt(m.id) <= now)) && !ledger.contains(m.id)
            }
            skipped += turn.size - pending.size
            if (pending.isEmpty()) { finish(); continue }
            if (group.isNotEmpty() && (group.size + pending.size > 40 ||
                    baseEstimate(p, group + pending) > minOf(4000, p.budget))) finish()
            if (automatic && windows.isNotEmpty()) break
            if (baseEstimate(p, pending) > p.budget)
                throw ChatError("单轮超出输入预算，请先提高预算")
            group.addAll(pending)
        }
        finish()
        if (windows.isEmpty()) throw ChatError("所选范围没有未整理的消息")
        val selected = if (automatic) windows.take(1) else windows
        val estimate = if (automatic) 0 else selected.sumOf { book.stageRequest(p, it, "").tokens }
        val rate = when (p.deepSeekModel()) { "flash" -> 1.0; "pro" -> 4.5; else -> null }
        val price = rate?.let { "按未命中估算输入 ¥%.5f～%.5f".format(estimate * it / 1e6, estimate * it * 2 / 1e6) }
            ?: "未配置适用费率，费用以服务商为准"
        ArchivePlan(book, version, epoch, selected, estimate, p, price, skipped, trigger)
    }

    suspend fun previewAutomatic(): StageTrace = withContext(Dispatchers.IO) {
        book.load()
        val ledger = book.ledger.value
        val policy = ledger.auto
        if (!policy.enabled) throw ChatError("本角色未开启自动整理")
        val now = book.automatic.clock()
        val status = schedule(now, ledger, book.messages(policy.anchor), false)
        if (status.first == 0L) throw ChatError(status.label)
        val plan = buildPlan(status.first, status.last, status.trigger.ifEmpty { DAILY })
        val window = plan.batches.first()
        val key = if (book.role.hasKey) book.role.key() else ""
        val request = book.stageRequest(plan.profile, window, key)
        val reserve = now.toLocalTime() < DAILY_TIME && ledger.receipts.none {
            it.last > policy.anchor && it.days?.contains(now.toLocalDate().toString()) == true
        }
        val output = book.automatic.outputLimit(policy, request, reserve, now)
        if (output >= 256) request.payload.put("max_tokens", output)
        validate(plan)
        request.trace(window, "自动整理预览 · ${status.label}", key)
    }

    suspend fun preview(firstId: Long = 1, lastId: Long = Long.MAX_VALUE): StageTrace = withContext(Dispatchers.IO) {
        val plan = plan(firstId, lastId)
        val window = plan.batches.first()
        val key = if (book.role.hasKey) book.role.key() else ""
        val request = book.stageRequest(plan.profile, window, key)
        validate(plan)
        request.trace(window, "离线预览 · 第 1 / ${plan.calls} 批", key)
    }

    private fun validate(plan: ArchivePlan) {
        if (plan.owner !== book || !book.scope.isActive || book.role.version != plan.version || book.epoch != plan.epoch)
            throw ChatError("角色配置或记录已更改，请重新确认整理范围")
    }

    @Synchronized fun start(plan: ArchivePlan): Job? {
        if (job?.isCompleted == false || !book.scope.isActive) return null
        autoRunning = plan.automatic
        progress.value = ArchiveStatus("准备整理…", true)
        val task = book.scope.launch(start = CoroutineStart.LAZY) {
            try {
                book.gate.withLock {
                    validate(plan)
                    if (!book.role.hasKey) throw ChatError("请先配置本角色的 API Key")
                    val old = book.ledger.value
                    if (plan.batches.any { w -> w.batch.any { old.contains(it.id) } })
                        throw ChatError("整理范围已变化，请重新预估")
                    if (!plan.automatic) book.commit(emptyList(), old.copy(start = plan.first.id, end = plan.last.id))
                }
                var written = 0
                for ((i, window) in plan.batches.withIndex()) {
                    ensureActive()
                    progress.update { it.copy(text = "${plan.trigger} · 第 ${i+1} / ${plan.calls} 批") }
                    written += process(plan, window, i < plan.batches.lastIndex)
                }
                val pending = book.ledger.value.conflicts.map { it.source }.toSet()
                val count = plan.batches.sumOf { w -> w.batch.count { it.id in pending } }
                val result = if (count > 0) "部分完成 · $count 条来源待修订" else "整理完成"
                progress.update { it.copy(text = "$result · 写入 $written 条") }
            } catch (_: CancellationException) {
                progress.update { it.copy(text = "已暂停 · 保留完成的批次，已提交请求可能计费") }
            } catch (e: Exception) {
                progress.update { it.copy(text = (e as? ChatError)?.message ?: "整理失败，可继续未完成批次") }
            } finally {
                progress.update { it.copy(busy = false) }
            }
        }
        task.invokeOnCompletion { book.automatic.wake() }
        job = task
        task.start()
        return task
    }

    suspend fun pause() {
        book.gate.withLock {
            if (autoRunning && state.value.busy) {
                val old = book.ledger.value
                book.commit(emptyList(), old.copy(auto = old.auto.copy(paused = true, reason = "已手动暂停")))
            }
            cancel()
        }
        book.automatic.wake()
    }

    private suspend fun process(plan: ArchivePlan, window: Window, remaining: Boolean): Int {
        val batch = window.batch
        val key = book.gate.withLock {
            validate(plan)
            book.role.key()
        }
        val manual = book.manualVersion
        val request = book.stageRequest(plan.profile, window, key)
        val serial = generation
        var trace = request.trace(window, plan.trigger, key)
        var reserved = false
        var received: BatchReceipt? = null
        val capture = Capture { change ->
            val raw = change(Trace(0))
            if (raw.raw != null) trace = trace.copy(response = raw.raw, usage = "${raw.elapsed} ms")
        }
        try {
            book.gate.withLock {
                validate(plan)
                currentCoroutineContext().ensureActive()
                if (manual != book.manualVersion) throw ChatError("记忆已更改，请重新预估")
                if (plan.automatic) {
                    book.automatic.reserve(plan, request)
                    reserved = true
                    trace = request.trace(window, plan.trigger, key)
                }
            }
            currentCoroutineContext().ensureActive()
            val response = book.api.request(plan.profile, key, request.payload, request.tokens, capture)
            val d = response.detail
            val tokens = response.tokens ?: ((d.inputTokens ?: request.tokens) +
                (d.outputTokens ?: messageTokens(response.memoryResponse)))
            val price = d.offPeakYuan?.let { " · 空闲参考 ¥%.6f".format(it) }.orEmpty()
            trace = trace.copy(actions = response.memoryResponse.redact(key),
                usage = "${response.latencyMs} ms · 输入 ${d.inputTokens ?: "约 " + request.tokens} / 输出 ${d.outputTokens ?: "—"} · $tokens Token$price")
            val now = book.automatic.clock()
            received = BatchReceipt(batch.first().id, batch.last().id, tokens, d.inputTokens, d.outputTokens,
                response.latencyMs, d.offPeakYuan, 0, now.toInstant().toEpochMilli(), plan.automatic,
                estimated = response.tokens == null && (d.inputTokens == null || d.outputTokens == null))
            if (response.memoryResponse.isBlank()) throw ChatError("整理正文不完整，保留未完成批次")
            val ops = operations(response.memoryResponse, key, strict = true)
            return book.gate.withLock {
                currentCoroutineContext().ensureActive()
                validate(plan)
                if (manual != book.manualVersion) throw ChatError("用户已修改记忆，丢弃过时结果，请重新预估")
                val changes = book.prepare(ops, request.refs, batch, archive = true, manualSnapshot = manual)
                val events = changes.events.map { it.redact(key) }
                val old = book.ledger.value
                val scanned = batch.map { it.id }.toSet()
                val conflicts = changes.conflicts.map {
                    // One automatic retry at the next daily check, then wait for manual review.
                    val retry = if (old.retryAt(it.source) != 0L) Long.MAX_VALUE else
                        now.toLocalDate().plusDays(1).atTime(DAILY_TIME).atZone(now.zone).toInstant().toEpochMilli()
                    val previous = old.conflicts.firstOrNull { c -> c.source == it.source }
                    it.copy(retryAt = retry, attempts = (previous?.attempts ?: 0) + 1)
                }
                val covered = batch.filterNot { msg -> conflicts.any { it.source == msg.id } }
                val receipt = received.copy(changes = changes.rows.size, partial = conflicts.isNotEmpty(),
                    days = covered.map { localDay(it.time, now.zone).toString() }.distinct(),
                    covered = if (covered.size.toLong() == received.last - received.first + 1) null else covered.map { it.id })
                val next = old.copy(receipts = old.receipts + receipt,
                    conflicts = old.conflicts.filterNot { it.source in scanned } + conflicts,
                    start = if (remaining || plan.automatic) old.start else 0,
                    end = if (remaining || plan.automatic) old.end else 0)
                val outcome = if (receipt.partial) "修订冲突" else "已完成"
                book.commit(changes.rows, if (plan.automatic) book.automatic.settle(next, receipt, outcome) else next)
                reserved = false
                trace = trace.copy(result = "$outcome · " + events.joinToString("\n").ifBlank { "无须修改" })
                if (serial == generation) progress.update { it.copy(events = events) }
                changes.rows.size
            }
        } catch (e: Exception) {
            trace = trace.copy(result = (e as? ChatError)?.message ?: "请求取消或写入失败")
            if (reserved && e !is CancellationException) book.automatic.failed(plan.epoch, e, received)
            throw e
        } finally {
            if (serial == generation && plan.epoch == book.epoch && book.scope.isActive)
                history.update { (it + trace).takeLast(30) }
        }
    }

    fun clearEvents() {
        generation++
        history.value = emptyList()
        progress.update { it.copy(events = emptyList()) }
    }

    @Synchronized internal fun cancelAutomatic() { if (autoRunning) job?.cancel() }
    fun cancel() { job?.cancel() }
}
