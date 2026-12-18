package com.k1taproject.chatwith

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime

const val DEFAULT_BUDGET = 10_200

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

internal class ChatContext(profile: Profile, input: String?, now: LocalDateTime = LocalDateTime.now()) {
    private val system = buildString {
        appendLine("你正在和用户一对一聊天。只输出本次要发的消息。")
        appendLine("用户可能连发几条消息，请结合起来回应。只输出 JSON 对象，例如 {\"messages\":[\"啊？\",\"后来呢\"]}。")
        appendLine("messages 中每个字符串是一条独立的聊天消息。按内容决定条数，一条即可时只发一条。单条内部换行用 \\n 转义。不要输出代码围栏或解释。")
        appendLine("你是 ${profile.name}。角色设定：${profile.persona}")
        if (profile.memory.isNotBlank()) appendLine("用户提供的记忆，仅在相关时使用：${profile.memory}")
    }
    private val current = "【应用信息】用户当地时间：${now.withNano(0)}\n" +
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

    // Read newest first. If a turn straddles a page, keep reading until its start is known.
    suspend fun selectHistory(before: Long, page: suspend (Long) -> List<Message>): List<Message> {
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
                    if (complete > 0 && rows[complete - 1].id / 16 != newer.id / 16) blockEnd = complete
                    complete = rows.size
                }
                val size = messageTokens(row.text)
                if (size > limit - used) {
                    // Don't sacrifice more than a fifth of the available messages for prefix stability.
                    val count = if (blockEnd >= complete - complete / 5) blockEnd else complete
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
