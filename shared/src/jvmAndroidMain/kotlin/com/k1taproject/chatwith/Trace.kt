package com.k1taproject.chatwith

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

data class RequestView(
    val model: String, val system: String, val persona: String, val memory: String,
    val input: String, val clock: String, val body: String, val parts: List<String>,
    val selected: Int, val available: Int, val selection: String, val estimate: Int,
    val budget: Int, val segments: Map<String, Int>, val recall: RecallView? = null
)

data class Bubble(val text: String, val delay: Long, val status: String = "排队")
data class Trace(
    val number: Long, val state: String = "组装中", val request: RequestView? = null,
    val raw: String? = null, val parse: String? = null, val bubbles: List<Bubble> = emptyList(),
    val elapsed: Long? = null, val tokens: Int? = null, val detail: TokenDetail? = null,
    val events: List<String> = emptyList(), val memoryEvents: List<String> = emptyList()
)

// One book per desktop role. Clearing a book also detaches any in-flight updates.
class TraceBook {
    private val sequence = AtomicLong()
    private val data = MutableStateFlow<List<Trace>>(emptyList())
    val rounds = data.asStateFlow()

    fun clear() { data.value = emptyList() }
    internal fun start(): Capture {
        val id = sequence.incrementAndGet()
        data.update { it + Trace(id) }
        return Capture { transform ->
            data.update { list ->
                if (list.lastOrNull()?.number != id) list else list.dropLast(1) + transform(list.last())
            }
        }
    }
}

internal class Capture(private val change: ((Trace) -> Trace) -> Unit) {
    fun sent(request: RequestView) = change { it.copy(request = request, state = "请求中") }
    fun received(body: String, ms: Long) = change { it.copy(raw = body, elapsed = ms) }
    fun parsed(mode: String) = change { it.copy(parse = mode) }
    fun memories(lines: List<String>) = change { it.copy(memoryEvents = it.memoryEvents + lines) }
    fun enqueue(answer: ModelReply, bubbles: List<Bubble>) = change {
        it.copy(elapsed = answer.latencyMs, tokens = answer.tokens, detail = answer.detail,
            bubbles = bubbles, state = "待发送")
    }
    fun step(index: Int, status: String) = change { t ->
        t.copy(state = status, bubbles = t.bubbles.mapIndexed { i, b -> if (index == i) b.copy(status = status) else b },
            events = t.events + "第 ${index + 1} 条 · $status")
    }
    fun end(status: String) = change { t ->
        t.copy(state = status, bubbles = t.bubbles.map {
            if (it.status == "已送达") it else it.copy(status = status)
        })
    }
}

fun commonPrefix(a: RequestView, b: RequestView): Int =
    a.parts.zip(b.parts).takeWhile { it.first == it.second }.size
