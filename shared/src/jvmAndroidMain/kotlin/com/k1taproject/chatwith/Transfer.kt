package com.k1taproject.chatwith

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.InputStream
import java.util.Base64

const val MAX_TRANSFER_BYTES = 16 * 1024 * 1024
const val PRIVACY_WARNING = "文件含可直接阅读的私人对话、角色资料和手写记忆。此试用版不导出新记忆库。请只保存到可信位置。"

data class RoleCopy(val profile: Profile, val messages: List<Message>) {
    fun uniqueName(names: Collection<String>): String {
        val base = profile.name
        if (base !in names) return base
        return generateSequence(1) { it + 1 }.map { "$base · 副本 $it" }.first { it !in names }
    }
}

private val auth = Regex("""(?i)(?:["']?(?:authorization|x-api-key|api[_-]?key)["']?\s*[:=]\s*["']?(?:bearer\s+)?[^\s"',}]+|bearer\s+[^\s"',}]+|\bsk-[a-z0-9_-]{12,})""")
internal fun String.redact(key: String): String {
    val cleaned = if (key.isEmpty()) this else replace(key, "•••")
    return auth.replace(cleaned, "•••")
}

// Only these fields cross the device boundary. IDs, keys, endpoints and runtime state stay local.
object Transfer {
    private val gson = Gson()

    fun encode(copy: RoleCopy, key: String = ""): ByteArray {
        val p = copy.profile
        fun safe(value: String): String {
            val text = value.redact(key)
            return if (p.endpoint.isNotBlank() && p.endpoint != Profile().endpoint)
                text.replace(p.endpoint, "•••") else text
        }
        val root = JsonObject().apply {
            addProperty("format", "ChatWith")
            addProperty("version", 1)
            addProperty("name", safe(p.name))
            addProperty("model", safe(p.model))
            addProperty("persona", safe(p.persona))
            addProperty("memory", safe(p.memory))
            addProperty("budget", p.budget)
            p.avatar?.let { addProperty("avatar", it) }
        }
        val rows = com.google.gson.JsonArray()
        for ((index, row) in copy.messages.withIndex()) {
            rows.add(JsonObject().apply {
                addProperty("order", index)
                addProperty("role", row.role)
                addProperty("text", safe(row.text))
                addProperty("time", row.time)
                row.tokens?.let { addProperty("tokens", it) }
                row.latencyMs?.let { addProperty("latencyMs", it) }
                row.detail?.let { add("detail", gson.toJsonTree(it)) }
            })
        }
        root.add("messages", rows)
        val bytes = gson.toJson(root).encodeToByteArray()
        if (bytes.size > MAX_TRANSFER_BYTES) throw ChatError("文件超过 16 MiB，无法导出")
        return bytes
    }

    private fun JsonObject.string(field: String) = getAsJsonPrimitive(field).also { require(it.isString) }.asString
    private fun JsonObject.number(field: String): Long? = get(field)?.asJsonPrimitive?.let {
        require(it.isNumber)
        it.asString.toLong().also { value -> require(value >= 0) }
    }
    private fun JsonObject.count(field: String) = number(field)?.also { require(it <= Int.MAX_VALUE) }?.toInt()

    private fun detail(obj: JsonObject): TokenDetail {
        val input = obj.count("inputTokens")
        val hit = obj.count("cacheHit")
        val miss = obj.count("cacheMiss")
        val budget = obj.count("inputBudget")
        require(budget == null || budget > 0)
        if (input != null) {
            require((hit ?: 0) <= input && (miss ?: 0) <= input)
            if (hit != null && miss != null) require(input - hit == miss)
        }
        val cost = obj.get("offPeakYuan")?.asJsonPrimitive?.let {
            require(it.isNumber && it.asDouble.isFinite() && it.asDouble >= 0)
            it.asDouble
        }
        return TokenDetail(obj.count("estimatedInput"), budget, input, obj.count("outputTokens"), hit, miss, cost)
    }

    fun read(stream: InputStream, validAvatar: (ByteArray) -> Boolean): RoleCopy = try {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            if (out.size() + n > MAX_TRANSFER_BYTES) throw ChatError("文件超过 16 MiB")
            out.write(buffer, 0, n)
        }
        val reader = JsonReader(out.toByteArray().decodeToString(throwOnInvalidSequence = true).reader())
        reader.strictness = Strictness.STRICT
        val root = JsonParser.parseReader(reader).asJsonObject
        require(reader.peek() == JsonToken.END_DOCUMENT)
        require(root.string("format") == "ChatWith")
        if (root.count("version") != 1) throw ChatError("不支持此版本的 ChatWith 文件")
        val avatar = if (!root.has("avatar")) null else root.string("avatar").also {
            require(it.length <= 256_000 && validAvatar(Base64.getDecoder().decode(it)))
        }
        val p = Profile(name = root.string("name").trim(), persona = root.string("persona"),
            memory = root.string("memory"), budget = root.count("budget")!!, avatar = avatar,
            model = root.string("model"))
        require(p.name.isNotBlank() && p.model.isNotBlank() && p.budget > 0)
        val messages = root.getAsJsonArray("messages").mapIndexed { i, item ->
            val obj = item.asJsonObject
            require(obj.count("order") == i)
            val role = obj.string("role")
            val text = obj.string("text")
            val latency = obj.number("latencyMs")
            val total = obj.count("tokens")
            val detail = obj.get("detail")?.let { detail(it.asJsonObject) }
            require(role in listOf("user", "assistant") && text.isNotBlank() && text.length <= 500_000)
            require(role == "assistant" || latency == null)
            require(latency != null || (total == null && detail == null))
            Message(role = role, text = text, time = obj.number("time")!!, latencyMs = latency, tokens = total, detail = detail)
        }
        RoleCopy(p, messages)
    } catch (e: ChatError) {
        throw e
    } catch (_: Exception) {
        throw ChatError("文件损坏或格式不正确，未导入任何数据")
    }
}

fun RoleCopy.overview(): String {
    fun day(t: Long) = java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val range = if (messages.isEmpty()) "" else "\n${day(messages.minOf { it.time })} 至 ${day(messages.maxOf { it.time })}"
    return "${profile.name} · ${messages.size} 条消息$range\n模型提示 · ${profile.model}"
}
