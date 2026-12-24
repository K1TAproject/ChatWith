package com.k1taproject.chatwith

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

// Approximate, including per-message framing. Never use this for billing.
internal fun messageTokens(text: String): Int = 4 + ((quarters(text) + 3) / 4).toInt()

private fun quarters(text: String): Long {
    var quarters = 0L
    for (c in text) quarters += when {
        c.isSurrogate() -> 4 // A supplementary code point occupies two UTF-16 units.
        c in 'a'..'z' || c in 'A'..'Z' || c == ' ' -> 1
        c.code < 128 -> 2
        else -> 4
    }
    return quarters
}

internal fun Profile.deepSeekModel(): String? {
    val url = chatUrl() ?: return null
    if (url.host != "api.deepseek.com" || url.port != 443 ||
        url.encodedPath !in listOf("/chat/completions", "/v1/chat/completions")) return null
    return when (model) {
        "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp" -> "flash"
        "deepseek-v4-pro" -> "pro"
        else -> null
    }
}

internal fun Profile.payload(messages: JSONArray): JSONObject =
    JSONObject().put("model", model).put("messages", messages).apply {
        if (deepSeekModel() != null)
            put("response_format", JSONObject().put("type", "json_object"))
    }

class ChatContext(private val profile: Profile, private val input: String?, now: LocalDateTime = LocalDateTime.now(),
    private val memoryBlock: String = "", private val recall: RecallView? = null,
    previous: Message? = null, pending: List<Message> = emptyList(), private val zone: ZoneId = ZoneId.systemDefault()) {
    private val today = now.toLocalDate()
    private val clock = buildString {
        append("用户当地时间：${now.withNano(0)} 星期${"一二三四五六日"[today.dayOfWeek.value - 1]}（$zone）")
        if (previous != null) {
            val last = Instant.ofEpochMilli(previous.time).atZone(zone).toLocalDateTime()
            val days = ChronoUnit.DAYS.between(last.toLocalDate(), today)
            append("\n上次交流：${last.withSecond(0).withNano(0)}")
            if (days > 0) append("，相隔${days}个日历日。旧话题中的节日、当天安排不自动延续到今天。")
        }
        pending.forEachIndexed { i, m ->
            val day = localDay(m.time, zone)
            if (day != today) append("\n本轮第${i + 1}条原发于 $day")
        }
    }
    private val system = buildString {
        appendLine("""只输出一个完整 JSON 对象，必须有 messages 和 memories 两个数组。禁止解释、代码围栏和对象外的文字。""")
        appendLine("""日常回复示例 {"messages":["啊？","后来呢"],"memories":[]}。即使只回一个字也遵守此格式。""")
        appendLine("""即时记忆示例 {"messages":["那后来找到了吗"],"memories":[{"op":"CREATE","text":"用户出门忘带钥匙","kind":"经历","reason":"用户自述","bubble":0}]}。""")
        appendLine("""一对一聊天，结合用户连发的消息自然回应。角色语气只作用于 messages。每条是一个非空字符串，至少一条，条数自定，内部换行用 \n 转义。""")
        appendLine("你是 ${profile.name}。角色设定：${profile.persona}")
        if (profile.memory.isNotBlank()) appendLine("用户提供的记忆，仅在相关时使用：${profile.memory}")
        appendLine(MEMORY_RULE)
        appendLine("回复和记忆以末条应用信息的当前日期为准。历史里的今天、明天按原发日期理解，未标日期的消息为今天。记录日不等于事件日，过去的计划不代表已发生。自然接话，无需报时或猜测节日。")
        appendLine("用 evidence 数组标明依据，示例 [{\"message\":1,\"quote\":\"原文片段\"}]，message 为本轮用户消息按行从1起的序号。未确认仅作线索，相关时可自然询问，勿反复追问。实际引用已提供记忆时可返回 usedMemories 编号数组。")
        appendLine("没有记忆操作时 memories 填 []。仅依据本轮用户原话时 bubble 为 0；来自你回复的经历必须填对应气泡序号（从 1 起），未说过的事不记录。")
    }
    private val current = memoryBlock + "【应用信息】$clock\n" +
        if (input == null) "【应用触发】请结合当前时间和已有聊天，自然地主动发一条短消息。不要虚构共同经历。"
        else "【用户消息】\n$input"
    private val model = profile.model
    private val required = messageTokens(system) + messageTokens(current) + 3
    private val limit = if (profile.deepSeekModel() == null) profile.budget
        else minOf(profile.budget, 1_000_000 - 4096)

    init {
        if (required > limit) throw ChatError(
            "角色设定、手写记忆和本轮输入合计约 $required Token，超过可用输入预算 $limit。请精简设定或调整预算后重试，消息已保留。")
    }
    internal val spare get() = limit - required

    private var clipped = false
    private var aligned = false

    internal fun view(history: List<Message>, available: Int, secret: String): RequestView {
        fun clean(text: String) = text.redact(secret)
        val json = request(history)
        val rows = json.getJSONArray("messages")
        val parts = (0 until rows.length()).map {
            val row = rows.getJSONObject(it)
            row.getString("role") + "\n" + clean(row.getString("content"))
        }
        val reason = when {
            aligned -> "超出预算，移出较早完整轮次并对齐前缀"
            clipped -> "超出预算，移出较早轮次，不拆分对话"
            else -> "全部保留"
        }
        val segments = linkedMapOf("系统规则与角色" to messageTokens(system) - (if (profile.memory.isBlank()) 0 else messageTokens(profile.memory) - 4),
            "手写记忆" to (messageTokens(profile.memory) - 4),
            "近期历史" to historyTokens(history),
            "合并输入" to (messageTokens(input.orEmpty()) - 4),
            "检索记忆" to (recall?.tokens ?: 0),
            "时间与协议" to (messageTokens(current) - messageTokens(input.orEmpty()) + 7 - (recall?.tokens ?: 0)))
        return RequestView(clean(model), clean(system), clean(profile.persona), clean(profile.memory),
            clean(input.orEmpty()), clock, clean(json.toString(2)), parts,
            history.size, available, reason, estimate(history), profile.budget, segments, recall)
    }

    // Project only delivered bubbles. Never replay a past memory operation.
    private fun oldDate(row: Message) = localDay(row.time, zone).takeUnless { it == today }

    private fun userContent(row: Message) = oldDate(row)?.let { "【历史 $it】\n${row.text}" } ?: row.text

    private fun assistantContent(texts: List<String>, row: Message): String {
        val date = oldDate(row)?.let { ",\"date\":\"$it\"" }.orEmpty()
        return """{"messages":${JSONArray(texts)},"memories":[]$date}"""
    }

    private fun sameReply(older: Message, newer: Message?) =
        older.role == "assistant" && newer?.role == "assistant" && newer.latencyMs == null &&
            localDay(older.time, zone) == localDay(newer.time, zone)

    private fun historyParts(history: List<Message>, add: (String, String) -> Unit) {
        val bubbles = mutableListOf<String>()
        var previous: Message? = null
        fun flush() {
            if (bubbles.isNotEmpty()) add("assistant", assistantContent(bubbles, checkNotNull(previous)))
            bubbles.clear()
        }
        for (m in history) {
            if (previous != null && !sameReply(previous, m)) flush()
            if (m.role == "assistant") bubbles.add(m.text) else add(m.role, userContent(m))
            previous = m
        }
        flush()
    }

    private fun historyTokens(history: List<Message>): Int {
        var tokens = 0
        historyParts(history) { _, text -> tokens += messageTokens(text) }
        return tokens
    }

    // Read newest first. If a turn straddles a page, keep reading until its start is known.
    suspend fun selectHistory(before: Long, available: Int? = null, page: suspend (Long) -> List<Message>): List<Message> {
        val rows = mutableListOf<Message>()
        var used = required
        var bubbleQuarters = 0L
        var complete = 0
        var blockEnd = 0
        var cursor = before
        while (true) {
            val older = page(cursor)
            if (older.isEmpty()) return rows.asReversed()
            for (row in older) {
                val newer = rows.lastOrNull()
                if (row.role == "assistant" && (newer?.role == "user" || newer?.latencyMs != null)) {
                    // Prefer a stable turn boundary within the newest block of 16 IDs.
                    fun block(n: Int) = (available?.let { it - n + 1L } ?: rows[n - 1].id) / 16
                    if (complete > 0 && block(complete) != block(rows.size)) blockEnd = complete
                    complete = rows.size
                }
                // Prepending a delivered bubble adds only a quoted string and a comma.
                val size = if (row.role != "assistant") messageTokens(userContent(row))
                else if (sameReply(row, newer)) {
                    val previous = (bubbleQuarters + 3) / 4
                    bubbleQuarters += quarters(JSONObject.quote(row.text) + ",")
                    ((bubbleQuarters + 3) / 4 - previous).toInt()
                } else {
                    bubbleQuarters = quarters(assistantContent(listOf(row.text), row))
                    4 + ((bubbleQuarters + 3) / 4).toInt()
                }
                if (size > limit - used) {
                    // Don't sacrifice more than a fifth of the available messages for prefix stability.
                    val count = if (blockEnd >= complete - complete / 5) blockEnd else complete
                    clipped = true
                    aligned = count < complete
                    return rows.take(count).asReversed()
                }
                rows.add(row)
                used += size
                cursor = row.id
            }
        }
    }

    fun estimate(history: List<Message>) = required + historyTokens(history)

    fun request(history: List<Message>): JSONObject {
        val messages = JSONArray()
        fun add(role: String, content: String) {
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        add("system", system)
        historyParts(history, ::add)
        add("user", current)
        return profile.payload(messages)
    }
}
