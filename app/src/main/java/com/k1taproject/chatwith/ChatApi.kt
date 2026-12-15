package com.k1taproject.chatwith

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class Profile(
    val endpoint: String = "https://api.deepseek.com",
    val model: String = "deepseek-flash",
    val name: String = "小满",
    val persona: String = "说话随意，有自己的想法，喜欢摄影。用简短的中文聊天。",
    val memory: String = ""
) {
    fun chatUrl() = endpoint.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null
    }?.newBuilder()?.apply {
        if (!endpoint.trimEnd('/').endsWith("/chat/completions")) addPathSegments("chat/completions")
    }?.build()
}

class ChatError(message: String) : Exception(message)

data class ModelReply(val messages: List<String>, val latencyMs: Long, val tokens: Int?)

internal fun parseMessages(content: String): List<String> {
    val text = content.trim().replaceFirst(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
        .removeSuffix("```").trim()
    fun lines(value: String) = value.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val objectStart = text.indexOf('{')
    val objectEnd = text.lastIndexOf('}')
    val payload = if (objectStart >= 0 && objectEnd > objectStart && text.contains("\"messages\""))
        text.substring(objectStart, objectEnd + 1)
    else text
    if (!payload.startsWith("{") && !payload.startsWith("[")) return lines(text)

    val obj = runCatching { JSONObject(payload) }.getOrNull()
    val array = obj?.optJSONArray("messages") ?: runCatching { JSONArray(payload) }.getOrNull()
    if (array != null) {
        return (0 until array.length()).mapNotNull {
            val item = array.opt(it)
            val value = item as? String ?: (item as? JSONObject)?.opt("content") as? String
            value?.trim()?.takeIf(String::isNotEmpty)
        }
    }
    for (field in listOf("messages", "content", "text", "reply", "message")) {
        (obj?.opt(field) as? String)?.let { return lines(it) }
    }
    // Recover complete strings from a truncated array without displaying its JSON wrapper.
    if (text.contains("\"messages\"") && text.contains('[')) {
        val strings = Regex(""""(?:\\.|[^"\\])*"""")
        return strings.findAll(text.substringAfter('[')).mapNotNull { match ->
            runCatching { JSONArray("[${match.value}]").getString(0).trim() }.getOrNull()
        }.filter { it.isNotEmpty() }.toList()
    }
    return if (obj != null || payload.startsWith('{') || payload.startsWith("[\"")) emptyList() else lines(text)
}

class ChatApi(private val client: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .retryOnConnectionFailure(false)
    .callTimeout(90, TimeUnit.SECONDS)
    .readTimeout(85, TimeUnit.SECONDS)
    .build()
) {
    fun request(profile: Profile, history: List<Message>, input: String?): JSONObject {
        val context = buildString {
            appendLine("你是 ${profile.name}，正在和用户一对一聊天。只输出本次要发的消息。")
            appendLine("角色设定：${profile.persona}")
            appendLine("用户可能连发几条消息，请结合起来回应。只输出 JSON 对象，例如 {\"messages\":[\"啊？\",\"后来呢\"]}。")
            appendLine("messages 中每个字符串是一条独立的聊天消息。按内容决定条数，一条即可时只发一条。单条内部换行用 \\n 转义。不要输出代码围栏或解释。")
            if (profile.memory.isNotBlank()) appendLine("用户提供的记忆，仅在相关时使用：${profile.memory}")
            append("用户当地时间：${LocalDateTime.now().withNano(0)}")
        }
        val messages = JSONArray()
        fun add(role: String, content: String) {
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        add("system", context)
        history.forEach { add(it.role, it.text) }
        add("user", input ?: "【应用触发】请结合当前时间和已有聊天，自然地主动发一条短消息。不要虚构共同经历。")
        return JSONObject().put("model", profile.model).put("messages", messages)
    }

    suspend fun reply(profile: Profile, key: String, history: List<Message>, input: String?): ModelReply {
        val url = profile.chatUrl() ?: throw ChatError("请检查 HTTPS 地址")
        if (key.isBlank() || key.any { it.code !in 33..126 }) throw ChatError("请检查 API Key")
        val body = request(profile, history, input).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url).header("Authorization", "Bearer $key").post(body).build()
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching { execute(call) })
        }
    }

    private fun execute(call: Call): ModelReply {
        val start = System.nanoTime()
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw ChatError(when (response.code) {
                    401, 403 -> "密钥无效或没有访问权限"
                    402 -> "服务余额不足"
                    404 -> "请检查接口地址和模型名"
                    429 -> "已限流或额度用尽，请稍后再试"
                    else -> "服务请求失败（HTTP ${response.code}）"
                })
                val json = JSONObject(response.body?.string().orEmpty())
                val text = json.optJSONArray("choices")?.optJSONObject(0)
                    ?.optJSONObject("message")?.opt("content") as? String
                if (text.isNullOrBlank()) throw ChatError("没有收到可用的文本回复")
                val tokens = json.optJSONObject("usage")?.optInt("total_tokens", -1)?.takeIf { it >= 0 }
                val messages = parseMessages(text)
                if (messages.isEmpty()) throw ChatError("未能解析出聊天消息，请重试")
                return ModelReply(messages, (System.nanoTime() - start) / 1_000_000, tokens)
            }
        } catch (e: IOException) {
            throw ChatError(when (e) {
                is UnknownHostException -> "无法解析接口域名，请检查网络和地址"
                is ConnectException -> "无法连接服务，请检查地址和端口"
                is SSLException -> "HTTPS 连接失败，请检查服务证书和设备时间"
                is InterruptedIOException -> "请求超时或中断，请检查网络"
                else -> "网络请求失败（${e.javaClass.simpleName}）"
            })
        } catch (_: org.json.JSONException) {
            throw ChatError("返回格式不符合 Chat Completions 接口")
        }
    }
}
