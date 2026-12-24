package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime

class Automatic internal constructor(private val book: MemoryBook) {
    private val current = MutableStateFlow(AutoStatus())
    val state = current.asStateFlow()
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val checking = Mutex()
    @Volatile internal var chatting = false
    internal var clock: () -> ZonedDateTime = { ZonedDateTime.now() }

    fun wake() { signals.trySend(Unit) }

    // Desktop sleeps until the next deadline. On Android the OS owns the alarm.
    fun watch(alarm: ((Long) -> Unit)? = null) = book.scope.launch {
        while (isActive) {
            try {
                val next = checkDue(run = alarm == null)
                alarm?.invoke(next.at)
                if (alarm != null || next.at == 0L) signals.receive()
                else withTimeoutOrNull((next.at - System.currentTimeMillis()).coerceIn(1000L, 15 * MINUTE)) {
                    signals.receive()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { delay(MINUTE) }
        }
    }

    suspend fun configure(enabled: Boolean, calls: Int, tokens: Int) = withContext(Dispatchers.IO) {
        require(calls in 1..100 && tokens in 1..1_000_000)
        book.load()
        book.gate.withLock {
            val ledger = book.ledger.value
            val previous = ledger.auto
            val anchor = if (enabled && previous.anchor < 0) book.store.lastId(book.role.id) ?: 0 else previous.anchor
            val updated = previous.copy(enabled = enabled, calls = calls, tokens = tokens, anchor = anchor,
                connection = book.role.version, paused = false, retryAt = 0, reason = "", failures = 0)
            book.commit(emptyList(), ledger.copy(auto = updated))
            if (!enabled) book.archive.cancelAutomatic()
        }
        wake()
    }

    suspend fun abandonManual() {
        book.gate.withLock {
            if (!book.archive.state.value.busy)
                book.commit(emptyList(), book.ledger.value.copy(start = 0, end = 0))
        }
        wake()
    }

    private suspend fun assess(): AutoStatus {
        val ledger = book.ledger.value
        val policy = ledger.auto
        if (!policy.enabled) return AutoStatus()
        val pending = book.messages(policy.anchor)
        val now = clock()
        val result = schedule(now, ledger, pending, chatting || book.archive.state.value.busy)
        return when {
            policy.connection != book.role.version -> result.copy(label = "连接已更改，请确认后继续", at = 0, trigger = "")
            !book.role.hasKey -> result.copy(label = "请配置本角色的 API Key", at = 0, trigger = "")
            else -> result
        }
    }

    suspend fun checkDue(run: Boolean = true): AutoStatus = withContext(Dispatchers.IO) {
        checking.withLock {
            book.load()
            var status = assess()
            current.value = status
            if (run && status.trigger.isNotEmpty()) {
                val epoch = book.epoch
                try {
                    val plan = book.archive.buildPlan(status.first, status.last, status.trigger)
                    val task = book.archive.start(plan)
                    try { task?.join() }
                    catch (e: CancellationException) { task?.cancel(); throw e }
                } catch (e: ChatError) {
                    failed(epoch, e)
                }
                status = assess()
                current.value = status
            }
            status
        }
    }

    internal fun outputLimit(auto: AutoPolicy, request: StageRequest, reserve: Boolean, now: ZonedDateTime): Int {
        val free = auto.tokens - auto.today(now).sumOf { it.tokens.toLong() } - if (reserve) 6000 else 0
        return (free - request.tokens).coerceIn(0, STAGE_OUTPUT.toLong()).toInt()
    }

    internal suspend fun reserve(plan: ArchivePlan, request: StageRequest) {
        val now = clock()
        val ms = now.toInstant().toEpochMilli()
        val ledger = book.ledger.value
        val policy = ledger.auto
        if (!policy.enabled || policy.paused || policy.connection != plan.version ||
            policy.retryAt > ms || ledger.end > 0 || chatting || plan.first.id <= policy.anchor)
            throw CancellationException("整理条件已变化")
        val charges = policy.today(now)
        val tonight = now.toLocalDate().atTime(DAILY_TIME).atZone(now.zone).toInstant().toEpochMilli()
        val tomorrow = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        val reserve = ms < tonight && ledger.receipts.none {
            it.last > policy.anchor && it.days?.contains(now.toLocalDate().toString()) == true
        }
        val output = outputLimit(policy, request, reserve, now)
        if (charges.size >= policy.calls - (if (reserve) 1 else 0) || output < 256) {
            val until = if (reserve) tonight else tomorrow
            val reason = if (reserve) "为晚间整理保留额度" else "本批预算不足，明日再试"
            book.commit(emptyList(), ledger.copy(auto = policy.copy(retryAt = until, reason = reason)))
            throw CancellationException(reason)
        }
        request.payload.put("max_tokens", output)
        val charge = AutoCharge(now.toLocalDate().toString(), request.tokens + output, ms)
        // Persist before sending. A process loss leaves a bounded reservation and delayed recovery.
        book.commit(emptyList(), ledger.copy(auto = policy.copy(charges = policy.charges + charge,
            retryAt = ms + 30 * MINUTE, reason = "上次请求可能计费，等待重试",
            lastOrdinary = if (plan.trigger == ORDINARY) ms else policy.lastOrdinary)))
    }

    internal fun settle(old: Ledger, receipt: BatchReceipt, status: String): Ledger {
        val policy = old.auto
        val last = policy.charges.last()
        val charge = last.copy(tokens = receipt.tokens ?: last.tokens, cost = receipt.cost,
            estimated = receipt.estimated, status = status)
        return old.copy(auto = policy.copy(charges = policy.charges.dropLast(1) + charge,
            failures = if (status == "未完成") policy.failures else 0, retryAt = 0, reason = ""))
    }

    internal suspend fun failed(epoch: Long, error: Exception, receipt: BatchReceipt? = null) {
        book.gate.withLock {
            if (epoch != book.epoch || !book.scope.isActive) return
            val ledger = book.ledger.value
            val old = if (receipt == null) ledger else settle(ledger, receipt, "未完成")
            val reason = (error as? ChatError)?.message ?: "整理失败"
            val transient = listOf("网络", "连接服务", "超时", "无法解析接口域名", "限流", "HTTP 5", "用户已修改",
                "整理正文不完整", "合并缺少完整正文", "没有收到可用的文本回复")
                .any { reason.contains(it) }
            val now = clock().toInstant().toEpochMilli()
            val failures = old.auto.failures + 1
            val retry = transient && failures < 3
            val wait = if (retry) now + failures * 30 * MINUTE else 0L
            val label = "$reason · 第 $failures 次失败" + if (retry) "，稍后重试" else "，请检查后手动恢复"
            book.commit(emptyList(), old.copy(auto = old.auto.copy(paused = !retry, reason = label, retryAt = wait, failures = failures)))
        }
    }
}
