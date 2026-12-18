package com.k1taproject.chatwith

import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val memoryKinds = listOf("事实", "经历", "偏好", "计划", "印象", "独立经历")

data class Memory(
    val id: Long = 0, val text: String = "", val kind: String = "事实",
    val tags: String = "", val people: String = "", val date: String = "",
    val importance: Int = 3, val pinned: Boolean = false, val locked: Boolean = false,
    val active: Boolean = true, val sources: List<Long> = emptyList(),
    val created: Long = System.currentTimeMillis(), val revision: Int = 0,
    val changes: List<String> = emptyList(), val mentioned: Long = 0,
    val model: String = "", @Transient val vector: ByteArray? = null
) {
    val deleted get() = text.isEmpty()
    internal fun revised(reason: String, previous: Memory? = null): Memory {
        val changed = previous != null && previous.text != text
        val log = java.time.LocalDate.now().toString() + " · " + reason +
            if (changed) "（原文：${previous!!.text}）" else ""
        return copy(revision = revision + 1, changes = changes + log,
            vector = if (changed) null else vector, model = if (changed) "" else model)
    }
}

// Row zero stores completed source ranges and usage atomically with each successful batch.
data class BatchReceipt(val first: Long, val last: Long, val tokens: Int?, val input: Int?,
    val output: Int?, val latency: Long, val cost: Double?, val changes: Int)
data class Ledger(val receipts: List<BatchReceipt> = emptyList(), val start: Long = 0, val end: Long = 0) {
    fun contains(id: Long) = receipts.any { id in it.first..it.last }
}

class MemoryBook internal constructor(
    private val store: History, internal val role: RoleSettings,
    internal val api: ChatApi, val vectors: LocalVectors?, internal val gate: Mutex
) {
    private val gson = Gson()
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val data = MutableStateFlow<List<Memory>>(emptyList())
    val items = data.asStateFlow()
    private val progress = MutableStateFlow(Ledger())
    val ledger = progress.asStateFlow()
    private var loaded = false
    @Volatile internal var epoch = 0L
    val archive = Archive(this)

    init {
        if (vectors != null) scope.launch {
            vectors.state.collectLatest { state ->
                if (state.ready) {
                    runCatching { load() }
                    data.map { list -> list.any { needsIndex(it) } }.distinctUntilChanged().collect {
                        if (it) indexMissing()
                    }
                }
            }
        }
    }

    fun needsIndex(m: Memory) = !m.deleted && m.active && (m.vector?.size != 2048 || m.model != vectors?.version)

    suspend fun load() = withContext(Dispatchers.IO) {
        gate.withLock {
            if (!scope.isActive) throw ChatError("角色已删除")
            if (!loaded) {
                val rows = store.readMemories(role.id)
                val list = rows.filter { it.number > 0 }.map { row ->
                    gson.fromJson(row.data, Memory::class.java).copy(id = row.number, vector = row.vector)
                }
                rows.firstOrNull { it.number == 0L }?.let { progress.value = gson.fromJson(it.data, Ledger::class.java) }
                data.value = list
                loaded = true
            }
        }
    }

    // Caller holds the role gate. Publish only after a committed transaction.
    internal suspend fun commit(notes: List<Memory>, ledger: Ledger? = null) {
        check(scope.isActive)
        val rows = notes.map { MemoryRow(it.id, gson.toJson(it), it.vector) }.toMutableList()
        if (ledger != null) rows.add(MemoryRow(0, gson.toJson(ledger), null))
        if (rows.isEmpty()) return
        withContext(NonCancellable) {
            store.writeMemories(role.id, rows)
            if (notes.isNotEmpty()) {
                val changed = notes.associateBy { it.id }
                val old = data.value
                val high = old.lastOrNull()?.id ?: 0L
                data.value = old.map { changed[it.id] ?: it } + changed.values.filter { it.id > high }.sortedBy { it.id }
            }
            if (ledger != null) progress.value = ledger
        }
    }

    private suspend fun indexMissing() {
        val runtime = vectors ?: return
        while (currentCoroutineContext().isActive && runtime.state.value.ready) {
            val batch = data.value.asSequence().filter(::needsIndex).take(12).toList()
            if (batch.isEmpty()) return
            val indexed = batch.map { m ->
                currentCoroutineContext().ensureActive()
                val bytes = packVector(runtime.embed(m.text) ?: return)
                m.copy(vector = bytes, model = runtime.version)
            }
            gate.withLock {
                val current = data.value.associateBy { it.id }
                commit(indexed.mapNotNull { entry ->
                    current[entry.id]?.takeIf { it.revision == entry.revision }?.copy(
                        vector = entry.vector, model = entry.model)
                })
            }
            delay(15)
        }
    }

    suspend fun save(m: Memory, delete: Boolean = false) = withContext(Dispatchers.IO) {
        load()
        gate.withLock {
            val old = data.value.firstOrNull { it.id == m.id }
            if (m.id != 0L && (old == null || old.deleted || old.revision != m.revision))
                throw ChatError("这条记忆已变化，请重新打开")
            if (!delete && m.text.isBlank()) throw ChatError("请填写记忆正文")
            val updated = when {
                delete -> Memory(id = m.id, sources = m.sources, active = false, revision = m.revision + 1)
                old == null -> m.copy(id = (data.value.lastOrNull()?.id ?: 0) + 1, text = m.text.trim()).revised("手动新增")
                else -> m.copy(text = m.text.trim(), vector = old.vector, model = old.model,
                    mentioned = old.mentioned).revised("手动修改", old)
            }
            commit(listOf(updated))
        }
    }

    suspend fun messages(): List<Message> = withContext(Dispatchers.IO) {
        val all = mutableListOf<Message>()
        var before = Long.MAX_VALUE
        while (true) {
            val page = store.recent(before, role.id)
            if (page.isEmpty()) break
            all.addAll(page)
            before = page.last().id
        }
        all.asReversed()
    }

    internal suspend fun reset(deleteRole: Boolean) {
        epoch++
        archive.cancel()
        archive.clearEvents()
        if (deleteRole) {
            scope.cancel()
            store.eraseMemories(role.id)
            data.value = emptyList()
        } else {
            // The memories survive clearing chat. Source IDs remain meaningful only while rows exist.
            commit(emptyList(), Ledger())
        }
    }

    fun stop() = scope.cancel()
}
