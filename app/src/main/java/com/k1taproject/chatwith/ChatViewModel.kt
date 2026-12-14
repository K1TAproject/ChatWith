package com.k1taproject.chatwith

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val store = (app as ChatApp).store
    val messages = store.dao.observe()
    val work = WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(PROBE)
    var profile by mutableStateOf(store.settings.profile())
    var configured by mutableStateOf(store.settings.hasKey)
    var editing by mutableStateOf(!configured)
    var draft by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    val isTyping = store.timing.isTyping
    private var turn = 0L
    private var replyJob: Job? = null
    var error by mutableStateOf<String?>(null)

    private fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? ChatError)?.message ?: "操作失败，请检查本机存储和密钥"
            } finally {
                busy = false
            }
        }
    }

    fun editDraft(value: String) {
        if (draft == value) return
        draft = value
        store.timing.edited(value.isNotEmpty())
    }

    fun send() {
        val input = draft.trim()
        if (input.isEmpty()) return
        replyJob?.cancel()
        val current = ++turn
        draft = ""
        store.timing.edited(false)
        error = null
        busy = true
        viewModelScope.launch {
            try {
                store.appendUser(input)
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
        replyJob = viewModelScope.launch {
            try {
                store.reply(merge = !immediate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) error = (e as? ChatError)?.message ?: "获取回复失败，请重试"
            } finally {
                if (isActive) busy = false
            }
        }
    }

    fun save(value: Profile, key: String, remove: Boolean) = runAction {
        store.save(value, key.trim(), remove)
        profile = value
        configured = store.settings.hasKey
        editing = false
    }

    fun clear() = runAction { store.clear() }

    fun schedule(remote: Boolean) {
        scheduleProbe(getApplication(), remote, store.settings.version)
    }

    fun cancel() = WorkManager.getInstance(getApplication()).cancelUniqueWork(PROBE)
}
