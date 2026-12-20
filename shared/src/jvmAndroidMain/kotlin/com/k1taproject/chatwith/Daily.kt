package com.k1taproject.chatwith

import java.time.ZonedDateTime

data class AutoStatus(val pending: Int = 0, val label: String = "未开启", val at: Long = 0,
    val trigger: String = "", val first: Long = 0, val last: Long = 0)

internal val DAILY_TIME = java.time.LocalTime.of(23, 59)
internal const val MINUTE = 60_000L
internal const val ORDINARY = "普通整理"
internal const val DAILY = "每日兜底"
internal const val RECOVERY = "补齐积压"

internal fun AutoPolicy.today(now: ZonedDateTime) = charges.filter {
    it.day == now.toLocalDate().toString() || localDay(it.at, now.zone) == now.toLocalDate()
}

internal fun schedule(now: ZonedDateTime, ledger: Ledger, messages: List<Message>, busy: Boolean): AutoStatus {
    val policy = ledger.auto
    if (!policy.enabled) return AutoStatus()
    val ms = now.toInstant().toEpochMilli()
    val waiting = messages.filter { it.id > policy.anchor && !ledger.contains(it.id) }
    if (waiting.isEmpty()) return AutoStatus(label = "没有待整理消息")
    val pending = waiting.filter { ledger.retryAt(it.id) <= ms }
    val retry = waiting.map { ledger.retryAt(it.id) }.filter { it > ms && it != Long.MAX_VALUE }.minOrNull()
    if (pending.isEmpty()) return AutoStatus(waiting.size,
        if (retry == null) "修订冲突，请手动复核" else "修订冲突，等待重新判断",
        if (policy.paused) 0 else retry ?: 0)
    val today = now.toLocalDate()
    val zone = now.zone
    val tonight = today.atTime(DAILY_TIME).atZone(zone).toInstant().toEpochMilli()
    val tomorrow = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val covered = ledger.receipts.filter { it.last > policy.anchor }.flatMap { it.days.orEmpty() }.toSet()
    val uncovered = pending.firstOrNull { localDay(it.time, zone).toString() !in covered }
    val firstDay = localDay(pending.first().time, zone)
    val backlog = firstDay < today && (firstDay.toString() !in covered || ms >= tonight || firstDay < today.minusDays(1))
    val daily = ms >= tonight && uncovered != null
    val normalAt = maxOf(pending.last().time + 30 * MINUTE, policy.lastOrdinary + 240 * MINUTE)
    val enough = pending.size >= 30 || pending.sumOf { messageTokens(it.text).toLong() } >= 2000
    val due = when {
        daily -> DAILY
        backlog -> RECOVERY
        enough && ms >= normalAt -> ORDINARY
        else -> ""
    }
    val result = AutoStatus(waiting.size, first = pending.first().id, last = pending.last().id)
    fun delay(reason: String, until: Long = 0) = result.copy(label = reason, at = until)
    if (policy.paused) return delay(policy.reason.ifBlank { "已暂停" })
    if (ledger.end > 0) return delay("手动整理未完成，请继续或结束手动任务")
    val charges = policy.today(now)
    if (charges.size >= policy.calls || charges.sumOf { it.tokens.toLong() } >= policy.tokens)
        return delay("今日自动额度已用完", tomorrow)
    if (policy.retryAt > ms) return delay(policy.reason, policy.retryAt)
    val fallback = if (ms < tonight) tonight else today.plusDays(1).atTime(DAILY_TIME).atZone(zone).toInstant().toEpochMilli()
    if (due.isEmpty()) return if (enough && normalAt < fallback) delay("等待空闲与间隔", normalAt)
        else delay("等待晚间检查", minOf(fallback, retry ?: fallback))
    if (busy || ms < pending.last().time + 5_000)
        return delay("等待本轮收发结束", ms + 10_000)
    if (due != DAILY && ms < tonight && charges.size >= policy.calls - 1 && today.toString() !in covered)
        return delay("为每日兜底预留一次请求", fallback)
    // At night give today's first uncovered turn priority over an old, large backlog.
    val start = if (daily && firstDay < today && pending.size > 40 && today.toString() !in covered) pending.firstOrNull { localDay(it.time, zone) == today } else null
    return result.copy(label = due, trigger = due, at = ms, first = start?.id ?: result.first)
}
