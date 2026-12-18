package com.k1taproject.chatwith

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// UI state belongs to each window/session. Both clients use the same send and retry transitions.
abstract class ConversationSession(private val engine: ChatEngine, private val scope: CoroutineScope) {
    abstract var draft: String
        protected set
    abstract var busy: Boolean
        protected set
    abstract var error: String?
    val isTyping = engine.timing.isTyping
    private var turn = 0L
    private var replyJob: Job? = null

    fun editDraft(value: String) {
        if (draft == value) return
        draft = value
        engine.timing.edited(value.isNotEmpty())
    }

    fun send() {
        val input = draft.trim()
        if (input.isEmpty()) return
        replyJob?.cancel()
        val current = ++turn
        draft = ""
        engine.timing.edited(false)
        error = null
        busy = true
        scope.launch {
            try {
                engine.appendUser(input)
                if (current == turn) scheduleReply()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                editDraft(listOf(input, draft).filter { it.isNotBlank() }.joinToString("\n"))
                error = "本地保存失败，消息已放回输入框"
                if (current == turn) busy = false
            }
        }
    }

    fun retry() {
        if (!busy) scheduleReply(immediate = true)
    }

    private fun scheduleReply(immediate: Boolean = false) {
        busy = true
        error = null
        replyJob = scope.launch {
            try {
                engine.reply(merge = !immediate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) error = (e as? ChatError)?.message ?: "获取回复失败，请重试"
            } finally {
                if (isActive) busy = false
            }
        }
    }

}
