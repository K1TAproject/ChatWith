package com.k1taproject.chatwith

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ChatApp
    private fun session(id: Int) = ChatSession(app, app.store(id), viewModelScope)
    val chats = mutableStateListOf<ChatSession>().apply {
        for (id in app.chatIds) add(session(id))
    }
    val previews = app.dao.previews()
    var current by mutableStateOf(chats.first { it.id == app.lastChat })
        private set
    var listing by mutableStateOf(false)
    var editor by mutableStateOf<ChatSession?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun open(id: Int) {
        current = chats.firstOrNull { it.id == id } ?: return
        app.lastChat = id
        listing = false
        edit(null)
    }

    fun edit(chat: ChatSession?) {
        error = null
        editor = chat
    }

    fun create() {
        val chat = session(app.nextId)
        chat.profile = Profile(name = "", persona = "")
        edit(chat)
    }

    fun delete(chat: ChatSession) {
        if (saving || editor !== chat || chat !in chats) return
        saving = true
        viewModelScope.launch {
            try {
                chat.cancel()
                app.delete(chat.id)
                chats.remove(chat)
                if (chats.isEmpty()) chats.add(session(app.lastChat))
                if (current === chat) current = chats.first { it.id == app.lastChat }
                edit(null)
                listing = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "删除失败，请检查本机存储"
            } finally {
                saving = false
            }
        }
    }

    fun save(profile: Profile, key: String, remove: Boolean, copy: ChatSession?, enter: Boolean) {
        val chat = editor ?: return
        if (saving) return
        if (chats.any { it.id != chat.id && it.profile.name == profile.name }) {
            error = "已有同名角色，请换个名字"
            return
        }
        saving = true
        error = null
        viewModelScope.launch {
            try {
                chat.save(profile, key.trim(), remove, copy)
                if (chat !in chats) {
                    app.register(chat.id)
                    chats.add(chat)
                }
                if (editor === chat) {
                    if (enter) open(chat.id) else edit(null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? ChatError)?.message ?: "保存失败，请检查本机存储和密钥"
            } finally {
                saving = false
            }
        }
    }
}

class ChatSession(private val app: Application, private val store: ChatStore, private val scope: CoroutineScope) {
    val id = store.id
    val messages = store.dao.observe(id)
    val usage = store.dao.usage(id)
    val lastReply = store.dao.lastReply(id)
    val work = WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(probeName(id))
    var profile by mutableStateOf(store.settings.profile())
    var configured by mutableStateOf(store.settings.hasKey)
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
        scope.launch {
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
        scope.launch {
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
        replyJob = scope.launch {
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

    suspend fun save(value: Profile, key: String, remove: Boolean, copy: ChatSession?) {
        val secret = if (copy == null) key else withContext(Dispatchers.IO) {
            if (value.endpoint != copy.store.settings.profile().endpoint) throw ChatError("连接地址已改变，请重新选择")
            copy.store.settings.key()
        }
        store.save(value, secret, remove)
        profile = value
        configured = store.settings.hasKey
        error = null
    }

    fun clear() = runAction { store.clear() }

    fun schedule(remote: Boolean) {
        scheduleProbe(app, remote, store.settings.version, id)
    }

    fun cancel() = WorkManager.getInstance(app).cancelUniqueWork(probeName(id))
}
