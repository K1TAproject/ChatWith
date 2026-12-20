package com.k1taproject.chatwith

import com.sun.jna.platform.win32.Crypt32Util
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.sql.ResultSet

private fun ResultSet.intOrNull(name: String) = getInt(name).takeUnless { wasNull() }
private fun ResultSet.row() = Message(
    id = getLong("id"), role = getString("role"), text = getString("body"), time = getLong("sent"),
    chatId = getInt("chat"), latencyMs = getLong("elapsed").takeUnless { wasNull() },
    tokens = intOrNull("total"), detail = if (getInt("details") == 0) null else TokenDetail(
        intOrNull("estimate"), intOrNull("budget"), intOrNull("input"), intOrNull("output"),
        intOrNull("hits"), intOrNull("misses"), getDouble("cost").takeUnless { wasNull() })
)

internal class WindowsDb(directory: Path) : History, AutoCloseable {
    val vectors by lazy {
        LocalVectors(directory.resolve("vectors").toFile()) {
            checkNotNull(WindowsDb::class.java.getResourceAsStream("/$BUNDLED_MODEL"))
        }
    }
    private val db = DriverManager.getConnection("jdbc:sqlite:" + Files.createDirectories(directory).resolve("chat.db"))
    val revision = MutableStateFlow(0L)
    init {
        db.createStatement().use {
            it.execute("PRAGMA foreign_keys=ON")
            it.execute("PRAGMA busy_timeout=3000")
            it.execute("PRAGMA secure_delete=ON")
            it.execute("""CREATE TABLE IF NOT EXISTS roles(
                id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE NOT NULL, persona TEXT, memory TEXT,
                avatar TEXT, budget INTEGER, endpoint TEXT, model TEXT, secret BLOB, version INTEGER DEFAULT 0)""")
            it.execute("""CREATE TABLE IF NOT EXISTS messages(
                id INTEGER PRIMARY KEY AUTOINCREMENT, chat INTEGER NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
                role TEXT, body TEXT, sent INTEGER, total INTEGER, elapsed INTEGER, details INTEGER,
                estimate INTEGER, budget INTEGER, input INTEGER, output INTEGER, hits INTEGER, misses INTEGER, cost REAL)""")
            it.execute("CREATE INDEX IF NOT EXISTS chat_idx ON messages(chat,id)")
            it.execute("""CREATE TABLE IF NOT EXISTS memories(
                chat INTEGER NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
                number INTEGER NOT NULL, data TEXT NOT NULL, vector BLOB, PRIMARY KEY(chat,number))""")
            it.execute("CREATE TABLE IF NOT EXISTS state(id INTEGER PRIMARY KEY, active INTEGER, dark INTEGER)")
            it.execute("INSERT OR IGNORE INTO state VALUES(1,0,NULL)")
        }
        if (ids().isEmpty()) create(Profile())
    }

    @Synchronized private fun exec(sql: String, vararg values: Any?) = db.prepareStatement(sql).use { s ->
        values.forEachIndexed { i, value -> s.setObject(i + 1, value) }
        s.executeUpdate()
    }

    @Synchronized private fun <T> query(sql: String, vararg values: Any?, read: (ResultSet) -> T): List<T> =
        db.prepareStatement(sql).use { s ->
            values.forEachIndexed { i, value -> s.setObject(i + 1, value) }
            s.executeQuery().use { r -> buildList { while (r.next()) add(read(r)) } }
        }

    @Synchronized private fun <T> transaction(notify: Boolean = true, action: () -> T): T {
        db.autoCommit = false
        return try {
            val result = action()
            db.commit()
            if (notify) revision.value++
            result
        } catch (failure: Throwable) {
            db.rollback()
            throw failure
        } finally {
            db.autoCommit = true
        }
    }

    fun ids() = query("SELECT id FROM roles ORDER BY id") { it.getInt(1) }
    var active: Int
        get() = query("SELECT active FROM state") { it.getInt(1) }.single()
        set(value) { exec("UPDATE state SET active=?", value) }
    var dark: Boolean?
        get() = query("SELECT dark FROM state") { it.intOrNull("dark")?.let { v -> v == 1 } }.single()
        set(value) { exec("UPDATE state SET dark=?", value?.let { if (it) 1 else 0 }) }

    private fun newId() = query("SELECT last_insert_rowid()") { it.getLong(1) }.single()
    private fun add(p: Profile, key: String): Int {
        validateProfile(p, key)
        exec("INSERT INTO roles(name,persona,memory,avatar,budget,endpoint,model,secret) VALUES(?,?,?,?,?,?,?,?)",
            p.name, p.persona, p.memory, p.avatar, p.budget, p.endpoint, p.model,
            key.takeIf { it.isNotEmpty() }?.let { Crypt32Util.cryptProtectData(it.encodeToByteArray()) })
        return newId().toInt()
    }

    fun create(p: Profile, key: String = "") = transaction { add(p, key) }
    fun importCopy(copy: RoleCopy, name: String) = transaction {
        val id = add(copy.profile.copy(name = name, endpoint = Profile().endpoint), "")
        for (row in copy.messages) write(row.copy(chatId = id))
        id
    }

    inner class Connection(override val id: Int) : RoleSettings {
        override val version get() = query("SELECT version FROM roles WHERE id=?", id) { it.getLong(1) }.single()
        override val hasKey get() = query("SELECT secret IS NOT NULL FROM roles WHERE id=?", id) { it.getBoolean(1) }.single()
        override fun profile() = query("SELECT name,persona,memory,avatar,budget,endpoint,model FROM roles WHERE id=?", id) {
            Profile(it.getString("endpoint"), it.getString("model"), it.getString("name"), it.getString("persona"),
                it.getString("memory"), it.getInt("budget"), it.getString("avatar"))
        }.single()

        override fun key(): String {
            val saved = query("SELECT secret FROM roles WHERE id=?", id) { it.getBytes(1) }.single()
                ?: throw ChatError("请先配置 API Key")
            return try {
                Crypt32Util.cryptUnprotectData(saved).decodeToString()
            } catch (_: Exception) {
                throw ChatError("Windows 无法解密此密钥，请重新配置")
            }
        }

        override fun save(profile: Profile, newKey: String, removeKey: Boolean) {
            validateProfile(profile, newKey)
            transaction {
                val old = this@Connection.profile()
                if (old == profile && newKey.isEmpty() && !removeKey) return@transaction
                if (old.endpoint != profile.endpoint && hasKey && !removeKey && newKey.isEmpty())
                    throw ChatError("更换地址后须重新输入或删除原密钥")
                exec("""UPDATE roles SET name=?,persona=?,memory=?,avatar=?,budget=?,endpoint=?,model=?,
                    version=version+1 WHERE id=?""", profile.name, profile.persona, profile.memory,
                    profile.avatar, profile.budget, profile.endpoint, profile.model, id)
                if (removeKey) exec("UPDATE roles SET secret=NULL WHERE id=?", id)
                else if (newKey.isNotEmpty()) exec("UPDATE roles SET secret=? WHERE id=?",
                    Crypt32Util.cryptProtectData(newKey.encodeToByteArray()), id)
            }
        }

        override fun clear() {
            transaction {
                exec("DELETE FROM roles WHERE id=?", id)
                val remaining = ids().firstOrNull() ?: add(Profile(), "")
                if (active == id) active = remaining
            }
        }
    }

    fun all(chat: Int) = query("SELECT * FROM messages WHERE chat=? ORDER BY id", chat) { it.row() }
    override suspend fun readMemories(chat: Int) = query("SELECT * FROM memories WHERE chat=? ORDER BY number", chat) {
        MemoryRow(it.getLong("number"), it.getString("data"), it.getBytes("vector"))
    }
    override suspend fun writeMemories(chat: Int, rows: List<MemoryRow>) = transaction(notify = false) {
        for (row in rows) exec("INSERT OR REPLACE INTO memories VALUES(?,?,?,?)", chat, row.number, row.data, row.vector)
    }
    override suspend fun eraseMemories(chat: Int) { exec("DELETE FROM memories WHERE chat=?", chat) }
    fun previews() = query("SELECT * FROM messages WHERE id IN (SELECT MAX(id) FROM messages GROUP BY chat)") {
        it.row()
    }.associateBy { it.chatId }
    override suspend fun recent(before: Long, chatId: Int) =
        query("SELECT * FROM messages WHERE chat=? AND id<? ORDER BY id DESC LIMIT 64", chatId, before) { it.row() }
    override suspend fun countBefore(before: Long, chatId: Int) =
        query("SELECT COUNT(*) FROM messages WHERE chat=? AND id<?", chatId, before) { it.getInt(1) }.single()
    override suspend fun unanswered(chatId: Int) = query("""SELECT * FROM messages WHERE chat=? AND id >
        COALESCE((SELECT MAX(id) FROM messages WHERE chat=? AND role='assistant'),0) ORDER BY id""", chatId, chatId) { it.row() }
    override suspend fun lastId(chatId: Int) =
        query("SELECT MAX(id) FROM messages WHERE chat=?", chatId) { it.getLong(1).takeUnless { _ -> it.wasNull() } }.single()

    private fun write(row: Message) {
        val d = row.detail
        exec("""INSERT INTO messages(chat,role,body,sent,total,elapsed,details,estimate,budget,input,output,hits,misses,cost)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""", row.chatId, row.role, row.text, row.time, row.tokens, row.latencyMs,
            if (d == null) 0 else 1, d?.estimatedInput, d?.inputBudget, d?.inputTokens, d?.outputTokens, d?.cacheHit, d?.cacheMiss, d?.offPeakYuan)
    }
    override suspend fun insert(messages: List<Message>) = transaction { messages.map { write(it); newId() } }
    override suspend fun clear(chatId: Int) { transaction { exec("DELETE FROM messages WHERE chat=?", chatId) } }
    @Synchronized override fun close() = db.close()
}
