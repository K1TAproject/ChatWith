package com.k1taproject.chatwith

import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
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
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

internal actual fun epochMillis(): Long = System.currentTimeMillis()

fun Profile.chatUrl() = endpoint.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null
    }?.newBuilder()?.apply {
        if (!endpoint.trimEnd('/').endsWith("/chat/completions")) addPathSegments("chat/completions")
    }?.build()

// Only a complete envelope can authorize writes. Text recovery is display-only.
internal fun strictObject(content: String): JSONObject? = runCatching {
    JsonReader(content.reader()).use { reader ->
        reader.strictness = Strictness.STRICT
        require(JsonParser.parseReader(reader).isJsonObject && reader.peek() == JsonToken.END_DOCUMENT)
        JSONObject(content)
    }
}.getOrNull()

internal fun parseMessages(content: String, mode: (String) -> Unit = {}): List<String> {
    mode("普通文本回退")
    val text = content.trim().replaceFirst(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
        .removeSuffix("```").trim()
    fun lines(value: String) = value.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val objectStart = text.indexOf('{')
    val objectEnd = text.lastIndexOf('}')
    val payload = if (objectStart >= 0 && (text.contains("\"messages\"") || text.contains("\"memories\"")))
        text.substring(objectStart, if (objectEnd > objectStart) objectEnd + 1 else text.length)
    else text
    if (!payload.startsWith("{") && !payload.startsWith("[")) return lines(text)

    val obj = runCatching { JSONObject(payload) }.getOrNull()
    val array = obj?.optJSONArray("messages") ?: runCatching { JSONArray(payload) }.getOrNull()
    if (array != null) {
        mode(if (obj != null && strictObject(content) != null && array.length() > 0 &&
            (0 until array.length()).all { (array.opt(it) as? String)?.isNotBlank() == true })
            "结构化 JSON 数组" else "兼容格式恢复")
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
    val start = Regex(""""messages"\s*:\s*\[""").find(text)
    if (start != null) {
        mode("截断 JSON 恢复")
        val strings = Regex("""\s*("(?:\\.|[^"\\])*")\s*(,|]|$)""")
        val partial = text.substring(start.range.last + 1).substringBefore("\"memories\"")
        return buildList {
            var index = 0
            while (index < partial.length) {
                val match = strings.matchAt(partial, index) ?: break
                val value = runCatching { JSONArray("[" + match.groupValues[1] + "]").getString(0).trim() }
                    .getOrNull() ?: break
                if (value.isNotEmpty()) add(value)
                if (match.groupValues[2] != ",") break
                index = match.range.last + 1
            }
        }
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
    internal suspend fun reply(profile: Profile, key: String, history: List<Message>, context: ChatContext, capture: Capture? = null): ModelReply {
        return request(profile, key, context.request(history), context.estimate(history), capture, false)
    }

    internal suspend fun request(profile: Profile, key: String, payload: JSONObject, estimate: Int,
        capture: Capture? = null, archive: Boolean = true): ModelReply {
        val url = profile.chatUrl() ?: throw ChatError("请检查 HTTPS 地址")
        if (key.isBlank() || key.any { it.code !in 33..126 }) throw ChatError("请检查 API Key")
        val body = payload.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url).header("Authorization", "Bearer $key").post(body).build()
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching { execute(call, profile, estimate, key, capture, archive) })
        }
    }

    private fun execute(call: Call, profile: Profile, estimate: Int, key: String, capture: Capture?, archive: Boolean): ModelReply {
        val start = System.nanoTime()
        try {
            call.execute().use { response ->
                val raw = response.body?.string().orEmpty()
                capture?.received(raw.redact(key), (System.nanoTime() - start) / 1_000_000)
                if (!response.isSuccessful) throw ChatError(when (response.code) {
                    401, 403 -> "密钥无效或没有访问权限"
                    402 -> "服务余额不足"
                    404 -> "请检查接口地址和模型名"
                    429 -> "已限流或额度用尽，请稍后再试"
                    else -> "服务请求失败（HTTP ${response.code}）"
                })
                val json = JSONObject(raw)
                val text = json.optJSONArray("choices")?.optJSONObject(0)
                    ?.optJSONObject("message")?.opt("content") as? String
                if (!archive && text.isNullOrBlank()) {
                    capture?.parsed("空响应")
                    throw ChatError("没有收到可用的文本回复")
                }
                val usage = json.optJSONObject("usage")
                val tokens = usage.count("total_tokens")
                val detail = tokenDetail(usage, profile, estimate)
                val messages = if (archive) emptyList() else parseMessages(text.orEmpty()) { capture?.parsed(it) }.map { it.redact(key) }
                if (!archive && messages.isEmpty()) throw ChatError("未能解析出聊天消息，请重试")
                val truncated = json.optJSONArray("choices")?.optJSONObject(0)?.optString("finish_reason") == "length"
                if (truncated) capture?.parsed("响应截断 · 仅恢复聊天")
                return ModelReply(messages, (System.nanoTime() - start) / 1_000_000, tokens, detail,
                    if (truncated) "" else text.orEmpty())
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

fun validateProfile(profile: Profile, newKey: String) {
    if (profile.chatUrl() == null) throw ChatError("请输入 HTTPS 接口地址，不含账号、查询参数或片段")
    if (profile.model.isBlank() || profile.name.isBlank()) throw ChatError("模型和昵称不能为空")
    if (profile.budget <= 0) throw ChatError("请输入正整数 Token 预算")
    if (newKey.any { it.code !in 33..126 }) throw ChatError("密钥包含无效字符")
}
