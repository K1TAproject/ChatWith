package com.k1taproject.chatwith

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime

// Approximate, including per-message framing. Never use this for billing.
internal fun messageTokens(text: String): Int {
    var quarters = 0L
    for (c in text) quarters += when {
        c.isSurrogate() -> 4 // A supplementary code point occupies two UTF-16 units.
        c in 'a'..'z' || c in 'A'..'Z' || c == ' ' -> 1
        c.code < 128 -> 2
        else -> 4
    }
    return 4 + ((quarters + 3) / 4).toInt()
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

class ChatContext(private val profile: Profile, private val input: String?, private val now: LocalDateTime = LocalDateTime.now(),
    private val memoryBlock: String = "", private val recall: RecallView? = null) {
    private val system = buildString {
        appendLine("你正在和用户一对一聊天。只输出本次要发的消息。")
        appendLine("用户可能连发几条消息，请结合起来回应。只输出 JSON 对象，例如 {\"messages\":[\"啊？\",\"后来呢\"]}。")
        appendLine("messages 中每个字符串是一条独立的聊天消息。按内容决定条数，一条即可时只发一条。单条内部换行用 \\n 转义。不要输出代码围栏或解释。")
        appendLine("你是 ${profile.name}。角色设定：${profile.persona}")
        if (profile.memory.isNotBlank()) appendLine("用户提供的记忆，仅在相关时使用：${profile.memory}")
        appendLine(MEMORY_RULE)
        appendLine("在 messages 同级可附 memories 数组。仅依据本轮用户原话时 bubble 为 0；来自你回复的经历必须填对应气泡序号（从 1 起），未说过的事不记录。")
    }
    private val current = memoryBlock + "【应用信息】用户当地时间：${now.withNano(0)}\n" +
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
            "近期历史" to history.sumOf { messageTokens(it.text) },
            "合并输入" to (messageTokens(input.orEmpty()) - 4),
            "检索记忆" to (recall?.tokens ?: 0),
            "时间与协议" to (messageTokens(current) - messageTokens(input.orEmpty()) + 7 - (recall?.tokens ?: 0)))
        return RequestView(clean(model), clean(system), clean(profile.persona), clean(profile.memory),
            clean(input.orEmpty()), now.withNano(0).toString(), clean(json.toString(2)), parts,
            history.size, available, reason, estimate(history), profile.budget, segments, recall)
    }

    // Read newest first. If a turn straddles a page, keep reading until its start is known.
    suspend fun selectHistory(before: Long, available: Int? = null, page: suspend (Long) -> List<Message>): List<Message> {
        val rows = mutableListOf<Message>()
        var used = required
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
                val size = messageTokens(row.text)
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

    fun estimate(history: List<Message>) = required + history.sumOf { messageTokens(it.text) }

    fun request(history: List<Message>): JSONObject {
        val messages = JSONArray()
        fun add(role: String, content: String) {
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        add("system", system)
        history.forEach { add(it.role, it.text) }
        add("user", current)
        return JSONObject().put("model", model).put("messages", messages)
    }
}
