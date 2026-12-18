package com.k1taproject.chatwith

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

private const val DRAFT_IDLE_MS = 8_000L

internal fun typingDelay(text: String, elapsed: Long = 0): Long {
    val length = text.count { !it.isLowSurrogate() }
    val range = when {
        length <= 2 || text.all { it in "…?!？！。～~." } -> 300L..800L
        length <= 10 -> 800L..1500L
        length <= 30 -> 1500L..3000L
        else -> 3000L..6000L
    }
    return (range.random(Random.Default) - elapsed).coerceAtLeast(0)
}

private val start = kotlin.time.TimeSource.Monotonic.markNow()

class ReplyTiming(private val now: () -> Long = { start.elapsedNow().inWholeMilliseconds }) {
    // Only activity timestamps cross this boundary. A draft is never model input.
    private class Edit(val time: Long, val hasDraft: Boolean)
    private val edits = MutableStateFlow(Edit(now(), false))
    private val typing = MutableStateFlow(false)
    val isTyping = typing.asStateFlow()

    fun edited(hasDraft: Boolean) {
        edits.value = Edit(now(), hasDraft)
    }

    suspend fun awaitRequest() {
        while (true) {
            val edit = edits.value
            val wait = edit.time + (if (edit.hasDraft) DRAFT_IDLE_MS else 1800L) - now()
            if (wait <= 0) return
            withTimeoutOrNull(wait) { edits.first { it !== edit } }
        }
    }

    suspend fun awaitDelivery(duration: Long, state: (Boolean) -> Unit = {}) {
        var paused: Boolean? = null
        var remaining = duration
        try {
            while (true) {
                val edit = edits.value
                val start = now()
                val pause = if (edit.hasDraft) edit.time + DRAFT_IDLE_MS - start else 0
                if (pause <= 0 && remaining <= 0) return
                if (paused != (pause > 0)) {
                    paused = pause > 0
                    state(paused)
                }
                typing.value = pause <= 0
                withTimeoutOrNull(if (pause > 0) pause else remaining) { edits.first { it !== edit } }
                if (pause <= 0) remaining -= now() - start
            }
        } finally {
            typing.value = false
        }
    }
}
