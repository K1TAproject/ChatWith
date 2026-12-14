package com.k1taproject.chatwith

import android.app.Application
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Entity
data class Message(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val text: String,
    val time: Long = System.currentTimeMillis(),
    val tokens: Int? = null,
    val latencyMs: Long? = null
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM Message ORDER BY id")
    fun observe(): Flow<List<Message>>

    @Query("SELECT * FROM Message WHERE id < :before ORDER BY id DESC LIMIT 20")
    suspend fun recent(before: Long = Long.MAX_VALUE): List<Message>

    @Query("SELECT * FROM Message WHERE id > COALESCE((SELECT MAX(id) FROM Message WHERE role = 'assistant'), 0) ORDER BY id")
    suspend fun unanswered(): List<Message>

    @Query("SELECT MAX(id) FROM Message")
    suspend fun lastId(): Long?

    @Insert
    suspend fun insert(messages: List<Message>): List<Long>

    @Query("DELETE FROM Message")
    suspend fun clear()
}

@Database(entities = [Message::class], version = 1)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chat(): ChatDao
}

class ChatApp : Application() {
    val store by lazy {
        val db = Room.databaseBuilder(this, ChatDatabase::class.java, "chat.db").build()
        ChatStore(db.chat(), Settings(this), ChatApi())
    }
}

class ChatStore(val dao: ChatDao, val settings: Settings, private val api: ChatApi) {
    private val lock = Mutex()
    private val replies = Mutex()
    private var activeReply: Job? = null
    val timing = ReplyTiming()

    suspend fun appendUser(input: String) = lock.withLock {
        activeReply?.cancel()
        dao.insert(listOf(Message(role = "user", text = input)))
        Unit
    }

    suspend fun reply(probeVersion: Long? = null, merge: Boolean = false) {
        if (probeVersion == null) replies.lock()
        else if (!replies.tryLock()) throw ChatError("正在对话，已跳过主动测试")
        try {
            withContext(Dispatchers.IO) { generateAndDeliver(probeVersion, merge) }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw ChatError("用户发来了新消息，已停止旧回复")
        } finally {
            replies.unlock()
        }
    }

    private suspend fun generateAndDeliver(probeVersion: Long?, merge: Boolean) {
        val profile: Profile
        val key: String
        val version: Long
        val pending: List<Message>
        val history: List<Message>
        lock.withLock {
            version = settings.version
            if (probeVersion != null && probeVersion != version)
                throw ChatError("配置已更改，请重新安排测试")
            pending = dao.unanswered()
            if (probeVersion != null && pending.isNotEmpty())
                throw ChatError("还有消息等待回复，已跳过主动测试")
            if (probeVersion == null && pending.isEmpty()) return
            history = dao.recent(pending.firstOrNull()?.id ?: Long.MAX_VALUE).asReversed()
            profile = settings.profile()
            key = settings.key()
            activeReply = currentCoroutineContext().job
        }

        // Network I/O must not block another user message.
        val input = if (probeVersion == null) pending.joinToString("\n") { it.text } else null
        var lastId = pending.lastOrNull()?.id ?: history.lastOrNull()?.id
        if (merge) timing.awaitRequest()
        currentCoroutineContext().ensureActive()
        val answer = api.reply(profile, key, history, input)
        for ((index, text) in answer.messages.withIndex()) {
            val first = index == 0
            timing.awaitDelivery(typingDelay(text, if (first) answer.latencyMs else 0))
            lock.withLock {
                currentCoroutineContext().ensureActive()
                if (version != settings.version || dao.lastId() != lastId)
                    throw ChatError("对话已更新，已丢弃过时回复")
                val message = Message(role = "assistant", text = text,
                    tokens = answer.tokens.takeIf { first }, latencyMs = answer.latencyMs.takeIf { first })
                lastId = dao.insert(listOf(message)).single()
            }
        }
    }

    suspend fun save(profile: Profile, newKey: String, removeKey: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock { settings.save(profile, newKey, removeKey) }
    }

    suspend fun clear() = lock.withLock { dao.clear() }
}
