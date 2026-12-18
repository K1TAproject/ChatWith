package com.k1taproject.chatwith

import android.app.Application
import androidx.core.content.edit
import androidx.room.Embedded
import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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

@Entity(indices = [Index("chatId")])
data class Message(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val text: String,
    val time: Long = System.currentTimeMillis(),
    val tokens: Int? = null,
    val latencyMs: Long? = null,
    @ColumnInfo(defaultValue = "1") val chatId: Int = 1,
    @Embedded val detail: TokenDetail? = null
)

data class Usage(val calls: Long, val reported: Long, val tokens: Long?, val averageMs: Double?,
    val cacheCalls: Long = 0, val hits: Long = 0, val misses: Long = 0) {
    val hitRate: Double? get() = if (hits + misses == 0L) null else 100.0 * hits / (hits + misses)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM Message WHERE chatId = :chatId ORDER BY id")
    fun observe(chatId: Int = 1): Flow<List<Message>>

    @Query("SELECT * FROM Message WHERE id IN (SELECT MAX(id) FROM Message GROUP BY chatId) ORDER BY id DESC")
    fun previews(): Flow<List<Message>>

    @Query("""SELECT COUNT(*) AS calls, COUNT(tokens) AS reported, SUM(tokens) AS tokens,
        AVG(latencyMs) AS averageMs, COUNT(cacheHit + cacheMiss) AS cacheCalls,
        COALESCE(SUM(CASE WHEN cacheMiss IS NOT NULL THEN cacheHit END), 0) AS hits,
        COALESCE(SUM(CASE WHEN cacheHit IS NOT NULL THEN cacheMiss END), 0) AS misses FROM Message
        WHERE chatId = :chatId AND role = 'assistant' AND latencyMs IS NOT NULL""")
    fun usage(chatId: Int): Flow<Usage>

    @Query("SELECT * FROM Message WHERE chatId = :chatId AND role = 'assistant' AND latencyMs IS NOT NULL ORDER BY id DESC LIMIT 1")
    fun lastReply(chatId: Int): Flow<Message?>

    @Query("SELECT * FROM Message WHERE chatId = :chatId AND id < :before ORDER BY id DESC LIMIT 64")
    suspend fun recent(before: Long = Long.MAX_VALUE, chatId: Int = 1): List<Message>

    @Query("""SELECT * FROM Message WHERE chatId = :chatId AND id > COALESCE(
        (SELECT MAX(id) FROM Message WHERE chatId = :chatId AND role = 'assistant'), 0) ORDER BY id""")
    suspend fun unanswered(chatId: Int = 1): List<Message>

    @Query("SELECT MAX(id) FROM Message WHERE chatId = :chatId")
    suspend fun lastId(chatId: Int = 1): Long?

    @Insert
    suspend fun insert(messages: List<Message>): List<Long>

    @Query("DELETE FROM Message WHERE chatId = :chatId")
    suspend fun clear(chatId: Int)
}

val addChatId = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Message ADD COLUMN chatId INTEGER NOT NULL DEFAULT 1")
        db.execSQL("CREATE INDEX index_Message_chatId ON Message(chatId)")
    }
}

val addUsage = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (name in listOf("estimatedInput", "inputBudget", "inputTokens", "outputTokens", "cacheHit", "cacheMiss")) {
            db.execSQL("ALTER TABLE Message ADD COLUMN $name INTEGER")
        }
        db.execSQL("ALTER TABLE Message ADD COLUMN offPeakYuan REAL")
    }
}

@Database(entities = [Message::class], version = 3)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chat(): ChatDao
}

class ChatApp : Application() {
    val dao by lazy {
        Room.databaseBuilder(this, ChatDatabase::class.java, "chat.db").addMigrations(addChatId, addUsage).build().chat()
    }
    private val api by lazy { ChatApi() }
    private val stores = mutableMapOf<Int, ChatStore>()
    private val chats by lazy { getSharedPreferences("chats", MODE_PRIVATE) }
    // Older installs have only a contiguous count. Never reuse a deleted ID (including pending work).
    private val highestId get() = chats.getInt("count", 1)
    val nextId get() = highestId + 1
    val chatIds get() = chats.getStringSet("ids", null)?.map { it.toInt() }?.sorted() ?: (1..highestId).toList()
    var lastChat: Int
        get() = chatIds.let { ids -> chats.getInt("last", 1).takeIf { it in ids } ?: ids.first() }
        set(value) { chats.edit { putInt("last", value) } }

    @Synchronized
    fun store(id: Int) = stores.getOrPut(id) { ChatStore(dao, Settings(this, id), api) }

    fun register(id: Int) {
        check(id == nextId)
        val ids = chatIds + id
        chats.edit { putInt("count", id); putStringSet("ids", ids.map { it.toString() }.toSet()) }
    }

    suspend fun delete(id: Int) {
        val remaining = (chatIds - id).ifEmpty { listOf(nextId) }
        val last = if (lastChat == id) remaining.first() else lastChat
        store(id).delete()
        chats.edit {
            putInt("count", maxOf(highestId, remaining.last()))
            putStringSet("ids", remaining.map { it.toString() }.toSet())
            putInt("last", last)
        }
        synchronized(this) { stores.remove(id) }
        getSystemService(android.app.NotificationManager::class.java).cancel(id)
    }
}

class ChatStore(val dao: ChatDao, val settings: Settings, private val api: ChatApi) {
    val id = settings.id
    private val lock = Mutex()
    private val replies = Mutex()
    private var deleted = false
    private var activeReply: Job? = null
    val timing = ReplyTiming()

    suspend fun appendUser(input: String) = lock.withLock {
        check(!deleted)
        activeReply?.cancel()
        dao.insert(listOf(Message(role = "user", text = input, chatId = id)))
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
        var lastId: Long?
        lock.withLock {
            check(!deleted)
            version = settings.version
            if (probeVersion != null && probeVersion != version)
                throw ChatError("配置已更改，请重新安排测试")
            pending = dao.unanswered(id)
            if (probeVersion != null && pending.isNotEmpty())
                throw ChatError("还有消息等待回复，已跳过主动测试")
            if (probeVersion == null && pending.isEmpty()) return
            lastId = pending.lastOrNull()?.id ?: dao.lastId(id)
            profile = settings.profile()
            key = settings.key()
            activeReply = currentCoroutineContext().job
        }

        // Network I/O must not block another user message.
        val input = if (probeVersion == null) pending.joinToString("\n") { it.text } else null
        if (merge) timing.awaitRequest()
        val context = ChatContext(profile, input)
        val history = context.selectHistory(pending.firstOrNull()?.id ?: Long.MAX_VALUE) { dao.recent(it, id) }
        currentCoroutineContext().ensureActive()
        if (version != settings.version) throw ChatError("配置已更改，请重试")
        val answer = api.reply(profile, key, history, context)
        for ((index, text) in answer.messages.withIndex()) {
            val first = index == 0
            timing.awaitDelivery(typingDelay(text, if (first) answer.latencyMs else 0))
            lock.withLock {
                currentCoroutineContext().ensureActive()
                if (version != settings.version || dao.lastId(id) != lastId)
                    throw ChatError("对话已更新，已丢弃过时回复")
                val message = Message(role = "assistant", text = text, chatId = id,
                    detail = answer.detail.takeIf { first }, tokens = answer.tokens.takeIf { first }, latencyMs = answer.latencyMs.takeIf { first })
                lastId = dao.insert(listOf(message)).single()
            }
        }
    }

    suspend fun save(profile: Profile, newKey: String, removeKey: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock { settings.save(profile, newKey, removeKey) }
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        lock.withLock {
            activeReply?.cancel()
            dao.clear(id)
            settings.clear()
            deleted = true
        }
    }

    suspend fun clear() = lock.withLock {
        activeReply?.cancel()
        dao.clear(id)
    }
}
