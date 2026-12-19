package com.k1taproject.chatwith

import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DeskChat(val settings: WindowsDb.Connection, val engine: ChatEngine, scope: CoroutineScope) :
    ConversationSession(engine, scope) {
    val id = settings.id
    var profile by mutableStateOf(settings.profile())
    var configured by mutableStateOf(settings.hasKey)
    override var draft by mutableStateOf("")
        protected set
    override var busy by mutableStateOf(false)
        protected set
    override var error by mutableStateOf<String?>(null)
}

internal class DesktopState(val db: WindowsDb, val scope: CoroutineScope, private val api: ChatApi = ChatApi()) {
    private fun chat(id: Int): DeskChat {
        val role = db.Connection(id)
        val engine = ChatEngine(db, role, api, TraceBook(), db.vectors)
        engine.memories.automatic.watch()
        return DeskChat(role, engine, scope)
    }
    val chats = mutableStateListOf<DeskChat>().apply { db.ids().forEach { add(chat(it)) } }
    var active by mutableStateOf(chats.firstOrNull { it.id == db.active } ?: chats.first())
    var dark by mutableStateOf(db.dark)
    var developer by mutableStateOf(false)
    var editor by mutableStateOf(false)
    var creating by mutableStateOf(false)
    var importing by mutableStateOf<RoleCopy?>(null)
    var working by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)

    fun open(c: DeskChat) {
        db.active = c.id
        active = c
    }

    fun close() {
        chats.forEach { it.engine.memories.stop() }
        db.vectors.close()
    }

    fun edit(create: Boolean) {
        creating = create
        editor = true
    }

    fun run(action: suspend () -> Unit) {
        if (working) return
        working = true
        scope.launch {
            try {
                action()
            } catch (e: Exception) {
                notice = (e as? ChatError)?.message ?: "操作失败，请检查文件、存储空间与 Windows 凭据"
            } finally {
                working = false
            }
        }
    }

    fun save(p: Profile, key: String, remove: Boolean, source: DeskChat?) = run {
        val current = active
        if (chats.any { (creating || it != current) && it.profile.name == p.name }) throw ChatError("已有同名角色")
        val newId = withContext(Dispatchers.IO) {
            val secret = source?.settings?.key() ?: key.trim()
            if (creating) db.create(p, secret)
            else {
                current.engine.save(p, secret, remove)
                null
            }
        }
        if (newId != null) add(newId)
        else {
            current.profile = p
            current.configured = current.settings.hasKey
            current.error = null
        }
        editor = false
    }

    private fun add(id: Int) {
        val copy = chat(id)
        chats.add(copy)
        open(copy)
    }

    fun importRole(data: RoleCopy, name: String) = run {
        val id = withContext(Dispatchers.IO) { db.importCopy(data, name.trim()) }
        add(id)
        importing = null
    }

    fun erase(delete: Boolean) = run {
        val target = active
        if (delete) {
            target.engine.delete()
            chats.remove(target)
            if (chats.isEmpty()) chats.add(chat(db.ids().single()))
            open(chats.first())
        } else {
            target.engine.clear()
            target.error = null
        }
        editor = false
    }
}
