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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

@Entity(tableName = "Message", indices = [Index("chatId")])
data class MessageRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val text: String,
    val time: Long = System.currentTimeMillis(),
    val tokens: Int? = null,
    val latencyMs: Long? = null,
    @ColumnInfo(defaultValue = "1") val chatId: Int = 1,
    @Embedded val detail: TokenDetail? = null
) {
    fun domain() = Message(id, role, text, time, tokens, latencyMs, chatId, detail)
}

@Dao
abstract class ChatDao : History {
    @Query("SELECT * FROM Memory WHERE chatId = :chatId ORDER BY number")
    abstract suspend fun memoryRows(chatId: Int): List<StoredMemory>

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    abstract suspend fun replaceMemories(rows: List<StoredMemory>)

    override suspend fun readMemories(chat: Int) = memoryRows(chat).map {
        MemoryRow(it.number, it.data, it.vector)
    }
    override suspend fun writeMemories(chat: Int, rows: List<MemoryRow>) =
        replaceMemories(rows.map { StoredMemory(chat, it.number, it.data, it.vector) })

    @Query("DELETE FROM Memory WHERE chatId = :chat")
    abstract override suspend fun eraseMemories(chat: Int)
    @Query("SELECT * FROM Message WHERE chatId = :chatId ORDER BY id")
    abstract fun observe(chatId: Int = 1): Flow<List<MessageRow>>

    @Query("SELECT * FROM Message WHERE id IN (SELECT MAX(id) FROM Message GROUP BY chatId) ORDER BY id DESC")
    abstract fun previews(): Flow<List<MessageRow>>

    @Query("""SELECT COUNT(*) AS calls, COUNT(tokens) AS reported, SUM(tokens) AS tokens,
        AVG(latencyMs) AS averageMs, COUNT(cacheHit + cacheMiss) AS cacheCalls,
        COALESCE(SUM(CASE WHEN cacheMiss IS NOT NULL THEN cacheHit END), 0) AS hits,
        COALESCE(SUM(CASE WHEN cacheHit IS NOT NULL THEN cacheMiss END), 0) AS misses FROM Message
        WHERE chatId = :chatId AND role = 'assistant' AND latencyMs IS NOT NULL""")
    abstract fun usage(chatId: Int): Flow<Usage>

    @Query("SELECT * FROM Message WHERE chatId = :chatId AND role = 'assistant' AND latencyMs IS NOT NULL ORDER BY id DESC LIMIT 1")
    abstract fun lastReply(chatId: Int): Flow<MessageRow?>

    @Query("SELECT * FROM Message WHERE chatId = :chatId AND id < :before ORDER BY id DESC LIMIT 64")
    abstract suspend fun recentRows(before: Long, chatId: Int): List<MessageRow>

    override suspend fun recent(before: Long, chatId: Int) = recentRows(before, chatId).map { it.domain() }

    @Query("SELECT COUNT(*) FROM Message WHERE chatId = :chatId AND id < :before")
    abstract override suspend fun countBefore(before: Long, chatId: Int): Int

    @Query("""SELECT * FROM Message WHERE chatId = :chatId AND id > COALESCE(
        (SELECT MAX(id) FROM Message WHERE chatId = :chatId AND role = 'assistant'), 0) ORDER BY id""")
    abstract suspend fun pendingRows(chatId: Int): List<MessageRow>

    override suspend fun unanswered(chatId: Int) = pendingRows(chatId).map { it.domain() }

    @Query("SELECT MAX(id) FROM Message WHERE chatId = :chatId")
    abstract override suspend fun lastId(chatId: Int): Long?

    @Insert
    abstract suspend fun insertRows(messages: List<MessageRow>): List<Long>

    override suspend fun insert(messages: List<Message>) = insertRows(messages.map {
        MessageRow(it.id, it.role, it.text, it.time, it.tokens, it.latencyMs, it.chatId, it.detail)
    })

    @Query("DELETE FROM Message WHERE chatId = :chatId")
    abstract override suspend fun clear(chatId: Int)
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

@Entity(tableName = "Memory", primaryKeys = ["chatId", "number"])
data class StoredMemory(val chatId: Int, val number: Long, val data: String, val vector: ByteArray?)

val addMemories = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS Memory (
            chatId INTEGER NOT NULL, number INTEGER NOT NULL, data TEXT NOT NULL, vector BLOB,
            PRIMARY KEY(chatId, number))""")
    }
}

@Database(entities = [MessageRow::class, StoredMemory::class], version = 4)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chat(): ChatDao
}

class ChatApp : Application() {
    override fun onCreate() {
        super.onCreate()
        chatIds.forEach { store(it) }
        val interrupted = chats.getInt("importing", 0)
        if (interrupted > 0 && interrupted !in chatIds) {
            CoroutineScope(Dispatchers.IO).launch {
                dao.clear(interrupted)
                Settings(this@ChatApp, interrupted).clear()
                if (chats.getInt("importing", 0) == interrupted) chats.edit { remove("importing") }
            }
        }
    }

    val dao by lazy {
        Room.databaseBuilder(this, ChatDatabase::class.java, "chat.db").addMigrations(addChatId, addUsage, addMemories).build().chat()
    }
    private val api by lazy { ChatApi() }
    private val vectors by lazy { LocalVectors(filesDir.resolve("vectors")) { assets.open(BUNDLED_MODEL) } }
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
    fun store(id: Int) = stores.getOrPut(id) {
        ChatStore(dao, Settings(this, id), api, vectors).also { store ->
            val alarm = ArchiveAlarm(this, id)
            store.alarm = alarm
            store.memories.automatic.watch(alarm::schedule)
        }
    }

    fun register(id: Int) {
        check(id == nextId)
        val ids = chatIds + id
        chats.edit { putInt("count", id); putStringSet("ids", ids.map { it.toString() }.toSet()) }
    }

    // Reserve an unpublished ID. Interrupted copies cannot become visible or be reused.
    suspend fun importCopy(copy: RoleCopy, name: String): Int = withContext(Dispatchers.IO + NonCancellable) {
        val oldIds = chatIds
        if (oldIds.any { Settings(this@ChatApp, it).profile().name == name }) throw ChatError("已有同名角色")
        val id = nextId
        val settings = Settings(this@ChatApp, id)
        val ids = oldIds.map { it.toString() }.toSet()
        val reservation = chats.edit().putInt("count", id).putStringSet("ids", ids).putInt("importing", id)
        check(reservation.commit())
        try {
            settings.save(copy.profile.copy(name = name, endpoint = Profile().endpoint), "", true)
            dao.insert(copy.messages.map { it.copy(id = 0, chatId = id) })
            val publish = chats.edit().putStringSet("ids", ids + id.toString()).remove("importing")
            check(publish.commit())
            id
        } catch (failure: Throwable) {
            chats.edit { putStringSet("ids", ids) }
            dao.clear(id)
            settings.clear()
            chats.edit { remove("importing") }
            throw failure
        }
    }

    suspend fun delete(id: Int) {
        val remaining = (chatIds - id).ifEmpty { listOf(nextId) }
        val last = if (lastChat == id) remaining.first() else lastChat
        store(id).delete()
        store(id).alarm?.remove()
        chats.edit {
            putInt("count", maxOf(highestId, remaining.last()))
            putStringSet("ids", remaining.map { it.toString() }.toSet())
            putInt("last", last)
        }
        synchronized(this) { stores.remove(id) }
        getSystemService(android.app.NotificationManager::class.java).cancel(id)
    }
}

class ChatStore(val dao: ChatDao, val settings: Settings, api: ChatApi, vectors: LocalVectors? = null) :
    ChatEngine(dao, settings, api, vectors = vectors) {
    internal var alarm: ArchiveAlarm? = null
}
