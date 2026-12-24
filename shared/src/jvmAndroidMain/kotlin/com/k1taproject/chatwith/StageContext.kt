package com.k1taproject.chatwith

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal fun localDay(ms: Long, zone: ZoneId = ZoneId.systemDefault()) =
    Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

internal const val STAGE_OUTPUT = 4096
internal data class Window(val batch: List<Message>, val background: List<Message>)
internal data class StageRequest(val payload: JSONObject, val tokens: Int, val refs: List<Memory>, val decisions: String)
data class StageTrace(val reason: String, val range: String, val context: String, val candidates: String,
    val request: String, val estimate: Int, val response: String = "", val actions: String = "",
    val result: String = "", val usage: String = "")

private fun messageJson(m: Message) = JSONObject().put("source", m.id).put("role", m.role)
    .put("date", localDay(m.time).toString()).put("text", m.text)

private fun instruction(p: Profile) = """整理聊天，只返回 JSON 对象 {"memories":[]}。每项须用 sources 数组引用本批新增消息的整数编号。可选 evidence 的 message 也用真实来源编号，quote 必须是对应原文。只读衔接和旧来源不是新证据。已即时记录的事件不要换说法再次创建。区分用户原话与角色说法。用户澄清误解时用 UPDATE 修订原印象，text 只写当前理解，旧判断放 reason，保留真实事件。例 {"op":"UPDATE","id":2,"version":1,"text":"他可能更喜欢小范围活动","reason":"用户澄清","sources":[7]}。仅当用户明确自述且尚未记录时，另用 CREATE 保存偏好，引用用户原话的来源。若前后状态都曾成立用替代；不同条件下均成立则保留条件。疑问不应升级为事实。逐条对照原话复核即时记忆，纠正主体、猜测和过度推断，必要时降为未确认或失效；疑似重复项核对含义后才可合并。
对照旧版本，新增证据仅证明补充部分。先处理待修订项；不能合并可另建相关条目。不同时间重演不合并，换述不重复计次。重点核对未确认项，提问、复述和角色猜测不算独立确认。只返回必要变更。
$MEMORY_RULE
按每条消息的 date 理解当天、明天和节日。整理日不是事件日，明确的相对日期可换算后写入记忆 date，勿推测计划已完成。
角色：${p.name}。${p.persona}"""

private fun payload(p: Profile, input: List<Message>, background: List<Message>, refs: List<Memory>): Pair<JSONObject, Int> {
    val rules = instruction(p)
    val content = JSONObject().put("整理日期", LocalDate.now().toString())
        .put("只读衔接", JSONArray().apply { background.forEach { put(messageJson(it)) } })
        .put("本批新增", JSONArray().apply { input.forEach { put(messageJson(it)) } })
        .put("已有记忆", JSONArray().apply {
            refs.forEach { n ->
                put(JSONObject().put("id", n.id).put("version", n.revision).put("kind", n.kind).put("text", n.text)
                    .put("date", n.date).put("people", n.people).put("active", n.active).put("locked", n.locked)
                    .put("sources", JSONArray(n.sources.takeLast(12)))
                    .put("证据性质", n.proof?.type).put("主体", n.proof?.subject).put("已确认", n.proof?.confirmed)
                    .put("topic", n.proof?.topic).put("condition", n.proof?.condition)
                    .put("疑似重复", n.proof?.similar?.filter { id -> refs.any { it.id == id } }?.let { JSONArray(it) })
                    .put("同源", JSONArray(n.sources.intersect(input.map { it.id }.toSet()).toList())))
            }
        }).toString()
    val messages = JSONArray().put(JSONObject().put("role", "system").put("content", rules))
        .put(JSONObject().put("role", "user").put("content", content))
    return p.payload(messages).put("max_tokens", STAGE_OUTPUT) to
        (messageTokens(rules) + messageTokens(content) + 3)
}

internal fun baseEstimate(p: Profile, group: List<Message>) = payload(p, group, emptyList(), emptyList()).second

internal fun MemoryBook.stageRequest(p: Profile, window: Window, key: String): StageRequest {
    val input = window.batch
    val query = input.joinToString(" ") { it.text }
    val ids = input.map { it.id }.toSet()
    val direct = items.value.filter { n -> !n.deleted && n.active && n.sources.any(ids::contains) }
    val recall = recall(query, "", RecallMode.HYBRID, 1500, key, stage = true)
    val targets = ledger.value.conflicts.filter { it.source in ids }.map { it.target }.toSet()
    val disputed = items.value.filter { it.id in targets && !it.deleted && it.active && !it.locked }
    val linked = direct.flatMap { it.proof?.similar.orEmpty() + it.proof?.related.orEmpty() }.toSet()
    val candidates = (disputed + direct + items.value.filter { it.active && !it.deleted && it.id in linked } +
        recall.picked).distinctBy { it.id }
    val refs = mutableListOf<Memory>()
    val reasons = ledger.value.conflicts.filter { it.source in ids }.map {
        "待修订 #${it.target} · 来源 ${it.source} · 已尝试 ${it.attempts} 次 · ${it.reason}"
    }.toMutableList()
    val base = baseEstimate(p, input)
    for (n in candidates) {
        val reason = when {
            refs.size >= 8 -> "候选上限"
            payload(p, input, emptyList(), refs + n).second > minOf(p.budget, base + 1500) -> "预算不足"
            else -> {
                refs.add(n)
                when (n) { in disputed -> "待修订目标"; in direct -> "来源直接关联"; else -> if (n.id in linked) "疑似重复" else "话题相关" }
            }
        }
        reasons.add("#${n.id} v${n.revision} · $reason")
    }
    val context = window.background.toMutableList()
    var built = payload(p, input, context, refs)
    while (built.second > p.budget && context.isNotEmpty()) {
        context.removeAt(0)
        built = payload(p, input, context, refs)
    }
    if (built.second > p.budget) throw ChatError("本批超出输入预算")
    val view = recall.view!!
    val decisions = (reasons + "检索评分 · ${view.mode}" + view.selected +
        view.excluded.filterNot { row -> (direct + disputed).any { row.startsWith("#${it.id} ") } }).joinToString("\n")
    return StageRequest(built.first, built.second, refs, decisions)
}

internal fun StageRequest.trace(window: Window, reason: String, key: String): StageTrace {
    val batch = window.batch
    val dates = batch.map { localDay(it.time) }.distinct().joinToString()
    val context = JSONObject(payload.getJSONArray("messages").getJSONObject(1).getString("content"))
        .getJSONArray("只读衔接").toString(2).redact(key)
    return StageTrace(reason, "#${batch.first().id} ～ #${batch.last().id} · ${batch.size} 条 · $dates",
        context, decisions.redact(key), payload.toString(2).redact(key), tokens)
}
