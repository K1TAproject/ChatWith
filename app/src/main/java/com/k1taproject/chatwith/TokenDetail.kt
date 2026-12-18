package com.k1taproject.chatwith

import org.json.JSONObject

data class TokenDetail(
    val estimatedInput: Int?,
    val inputBudget: Int?,
    val inputTokens: Int?,
    val outputTokens: Int?,
    val cacheHit: Int?,
    val cacheMiss: Int?,
    val offPeakYuan: Double?
)

internal fun JSONObject?.count(field: String): Int? =
    (this?.opt(field) as? Number)?.toString()?.toIntOrNull()?.takeIf { it >= 0 }

internal fun tokenDetail(usage: JSONObject?, profile: Profile, estimate: Int): TokenDetail {
    val input = usage.count("prompt_tokens")
    val output = usage.count("completion_tokens")
    val direct = usage?.has("prompt_cache_hit_tokens") == true || usage?.has("prompt_cache_miss_tokens") == true
    var hit = if (direct) usage.count("prompt_cache_hit_tokens")
        else usage?.optJSONObject("prompt_tokens_details").count("cached_tokens")
    var miss = usage.count("prompt_cache_miss_tokens")
    if (!direct && input != null && hit != null && hit <= input) miss = input - hit
    if (input != null && ((hit ?: 0) > input || (miss ?: 0) > input ||
            (hit != null && miss != null && hit != input - miss))) {
        hit = null
        miss = null
    }
    // Official CNY list prices on 2026-12-18. Show both tariffs, never guess a holiday or billing plan.
    val cost = if (hit == null || miss == null || output == null) null else when (profile.deepSeekModel()) {
        "flash" -> (hit * 0.02 + miss + output * 4.0) / 1_000_000
        "pro" -> (hit * 0.15 + miss * 4.5 + output * 13.5) / 1_000_000
        else -> null
    }
    return TokenDetail(estimate, profile.budget, input, output, hit, miss, cost)
}
