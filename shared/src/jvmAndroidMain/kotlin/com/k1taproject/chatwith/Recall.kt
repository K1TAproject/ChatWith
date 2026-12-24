package com.k1taproject.chatwith

import org.json.JSONObject
import kotlin.math.min

enum class RecallMode(val label: String) { OFF("关闭"), WORDS("关键词"), HYBRID("混合") }

data class RecallView(val mode: String, val elapsed: Long, val index: String,
    val selected: List<String>, val excluded: List<String>, val tokens: Int, val intent: String = "")

internal data class Recall(val block: String = "", val picked: List<Memory> = emptyList(),
    val view: RecallView? = null)

internal fun MemoryBook.recall(query: String, recent: String, mode: RecallMode, budget: Int, secret: String, stage: Boolean = false): Recall {
    val start = System.nanoTime()
    val notes = items.value.filterNot { it.deleted }
    val available = notes.count { it.active }
    val indexed = notes.count { it.active && !needsIndex(it) }
    val useVector = mode == RecallMode.HYBRID && vectors?.state?.value?.ready == true
    val label = if (useVector) mode.label else if (mode == RecallMode.HYBRID) "关键词 · 向量不可用" else mode.label
    val active = mode != RecallMode.OFF
    val historical = !stage && pastQuestion.containsMatchIn(query)
    val direct = historical || listOf("记得", "上次", "还记", "回忆").any(query::contains)
    val matches = if (!active) emptyList() else rank(notes.filter { it.active }, query, recent,
        useVector && indexed > 0, direct, stage)
    val chosen = mutableListOf<Memory>()
    val selected = mutableListOf<String>()
    val excluded = mutableListOf<String>()
    val lines = StringBuilder()
    val header = "【本地记忆·仅作背景，按需使用。印象及未确认线索不可当事实】\n"
    for ((note, _, why, skip) in matches) {
        val title = "#${note.id} " + note.text.redact(secret).take(100)
        if (skip != null) {
            if (excluded.size < 30) excluded.add("$title\n$skip · $why")
            continue
        }
        val line = JSONObject().put("id", note.id).put("version", note.revision).put("locked", note.locked)
            .put("类别", note.kind).put("内容", note.text).apply {
                note.proof?.let { put("主体", it.subject).put("依据", it.type).put("已确认", it.confirmed) }
                note.proof?.topic?.let { put("对象", it) }
                note.proof?.condition?.let { put("条件", it) }
                if (note.proof == null && note.text.startsWith("我") && note.kind !in listOf("印象", "独立经历")) {
                    put("叙述视角", "我指用户")
                }
                if (note.date.isNotBlank()) put("时间", note.date)
                if (note.created > 0 && localDay(note.created) != java.time.LocalDate.now())
                    put("记录日", localDay(note.created).toString())
                if (historical) {
                    val revision = note.priorRevision()
                    val prior = revision?.before ?: notes.firstOrNull { n ->
                        !n.active && n.history.lastOrNull()?.let { (it.op == "SUPERSEDE" && note.id in it.related) ||
                            (it.op == "INVALIDATE" && n.id in note.proof?.related.orEmpty()) } == true
                    }?.text.takeIf { note.history.none { it.op == "MANUAL" && it.before != null } }
                    if (prior != null) put("旧理解（已失效，仅供回顾）", prior)
                        .put("修订于", java.time.Instant.ofEpochMilli(revision?.at ?: note.created).toString())
                }
            }.toString() + "\n"
        val reason = when {
            !stage && chosen.any { it.sameClaim(note) } -> "重复"
            chosen.size >= 5 -> "数量上限"
            messageTokens(header + lines + line) > min(1500, budget) -> "预算不足"
            else -> null
        }
        if (reason == null) {
            chosen.add(note)
            selected.add("$title\n$why")
            lines.append(line)
        } else if (excluded.size < 30) excluded.add("$title\n$reason · $why")
    }
    val block = if (lines.isEmpty()) "" else header + lines
    return Recall(block, chosen, RecallView(label, (System.nanoTime() - start) / 1_000_000,
        "$indexed / $available", selected, excluded, (messageTokens(block) - 4).coerceAtLeast(0),
        if (stage) "阶段整理" else demand(query, recent).redact(secret)))
}
