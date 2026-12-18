package com.k1taproject.chatwith

const val DEFAULT_BUDGET = 10_200

data class Profile(
    val endpoint: String = "https://api.deepseek.com",
    val model: String = "deepseek-flash",
    val name: String = "小满",
    val persona: String = "说话随意，有自己的想法，喜欢摄影。用简短的中文聊天。",
    val memory: String = "",
    val budget: Int = DEFAULT_BUDGET,
    val avatar: String? = null
)

class ChatError(message: String) : Exception(message)

data class ModelReply(val messages: List<String>, val latencyMs: Long, val tokens: Int?, val detail: TokenDetail,
    val memoryResponse: String = "")

data class TokenDetail(
    val estimatedInput: Int?,
    val inputBudget: Int?,
    val inputTokens: Int?,
    val outputTokens: Int?,
    val cacheHit: Int?,
    val cacheMiss: Int?,
    val offPeakYuan: Double?
)

data class Message(
    val id: Long = 0,
    val role: String,
    val text: String,
    val time: Long = epochMillis(),
    val tokens: Int? = null,
    val latencyMs: Long? = null,
    val chatId: Int = 1,
    val detail: TokenDetail? = null
)

data class Usage(val calls: Long, val reported: Long, val tokens: Long?, val averageMs: Double?,
    val cacheCalls: Long = 0, val hits: Long = 0, val misses: Long = 0) {
    val hitRate: Double? get() = if (hits + misses == 0L) null else 100.0 * hits / (hits + misses)
}

internal expect fun epochMillis(): Long

data class MemoryRow(val number: Long, val data: String, val vector: ByteArray?)

interface History {
    suspend fun readMemories(chat: Int): List<MemoryRow>
    suspend fun writeMemories(chat: Int, rows: List<MemoryRow>)
    suspend fun eraseMemories(chat: Int)
    suspend fun recent(before: Long = Long.MAX_VALUE, chatId: Int = 1): List<Message>
    suspend fun unanswered(chatId: Int = 1): List<Message>
    suspend fun lastId(chatId: Int = 1): Long?
    suspend fun countBefore(before: Long, chatId: Int): Int
    suspend fun insert(messages: List<Message>): List<Long>
    suspend fun clear(chatId: Int)
}

interface RoleSettings {
    val id: Int
    val version: Long
    val hasKey: Boolean
    fun profile(): Profile
    fun key(): String
    fun save(profile: Profile, newKey: String, removeKey: Boolean)
    fun clear()
}

fun usage(rows: List<Message>): Usage {
    val turns = rows.filter { it.role == "assistant" && it.latencyMs != null }
    val reported = turns.mapNotNull { it.tokens }
    val paired = turns.mapNotNull { it.detail }.filter { it.cacheHit != null && it.cacheMiss != null }
    return Usage(turns.size.toLong(), reported.size.toLong(), reported.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() },
        turns.takeIf { it.isNotEmpty() }?.map { it.latencyMs!! }?.average(),
        paired.size.toLong(), paired.sumOf { it.cacheHit!!.toLong() }, paired.sumOf { it.cacheMiss!!.toLong() })
}
