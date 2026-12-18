package com.k1taproject.chatwith

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

@Composable
private fun Detail(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant,
    fontSize = 13.sp, lineHeight = 20.sp)

@Composable
private fun Segments(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(c.surfaceVariant, RoundedCornerShape(14.dp)).padding(4.dp)) {
        labels.forEachIndexed { index, label ->
            Box(Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                .background(if (index == selected) c.primary else c.surfaceVariant)
                .clickable { onSelect(index) }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(label, fontSize = 14.sp, color = if (index == selected) c.onPrimary else c.onSurface)
            }
        }
    }
}

@Composable
internal fun MemoryPage(book: MemoryBook, name: String, onBack: () -> Unit, offline: @Composable (LocalVectors) -> Unit) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val records by book.items.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Memory?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val filtered = remember(records, query) {
        records.filter { !it.deleted && listOf(it.text, it.tags, it.kind, it.people, it.date).any { s -> s.contains(query.trim(), true) } }
            .sortedWith(compareByDescending<Memory> { it.pinned }.thenByDescending { it.id })
    }
    LaunchedEffect(book) {
        try { book.load() } catch (_: Exception) { error = "无法读取本地记忆" }
    }
    fun save(note: Memory, delete: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                book.save(note, delete)
                editing = null
                error = null
            } catch (e: Exception) { error = (e as? ChatError)?.message ?: "保存失败" }
            finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (editing == null) onBack() else { editing = null; error = null } }) {
                Text(if (editing == null) "返回" else "取消")
            }
            Text(if (editing == null) "$name · 记忆库" else if (editing!!.id == 0L) "新增记忆" else "记忆详情",
                Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 18.sp, maxLines = 1)
            if (editing != null) Button(enabled = !busy && editing!!.text.isNotBlank(),
                onClick = { save(editing!!, false) }) { Text("保存") }
            else if (tab == 0) TextButton(onClick = { editing = Memory() }) { Text("＋ 新增") }
        }
        error?.let { Text(it, color = c.error) }
        val note = editing
        if (note != null) {
            MemoryDetail(book, note, { editing = it }, { save(note, true) })
        } else {
            Segments(listOf("记忆", "整理历史", "语义检索"), tab) { tab = it }
            when (tab) {
                0 -> {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("搜索正文、标签、人物、日期") })
                    Detail("${filtered.size} 条记忆   ·   ${filtered.count { it.pinned }} 条固定   ·   ${filtered.count { it.locked }} 条锁定")
                    if (filtered.isEmpty()) {
                        Spacer(Modifier.weight(1f))
                        Text(if (query.isBlank()) "还没有记忆" else "没有匹配的记忆",
                            Modifier.align(Alignment.CenterHorizontally), fontWeight = FontWeight.SemiBold)
                        if (query.isBlank()) Detail("聊天时角色可以自行记录和修正记忆。也可以在「整理历史」中选择一段旧对话，或手动新增。")
                        Spacer(Modifier.weight(1f))
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        items(filtered, key = { it.id }) { row ->
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                .background(c.surfaceVariant).clickable { editing = row }.padding(15.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Detail(listOfNotNull(row.kind, row.date.ifBlank { null },
                                    "固定".takeIf { row.pinned }, "锁定".takeIf { row.locked },
                                    "已失效".takeUnless { row.active }).joinToString("  ·  "))
                                Text(row.text, fontSize = 15.sp, lineHeight = 23.sp)
                                Detail("#${row.id}   ${row.tags}   ·   ${row.sources.size} 条来源")
                            }
                        }
                    }
                }
                1 -> ArchivePanel(book)
                else -> book.vectors?.let { runtime ->
                    val state by runtime.state.collectAsState()
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("BGE-small-zh-v1.5", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Detail("中文语义检索  ·  INT8  ·  约 23 MiB\nBAAI · MIT  /  Xenova ONNX · Hugging Face")
                        Text(state.label)
                        val valid = records.filter { it.active && !it.deleted }
                        val done = valid.count { !book.needsIndex(it) }
                        if (state.ready) {
                            Detail("已建立索引  $done / ${valid.size} 条")
                            if (done < valid.size) LinearProgressIndicator(Modifier.fillMaxWidth())
                            OutlinedButton(onClick = runtime::remove) { Text("移除本机模型") }
                        } else if (state.working) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            TextButton(onClick = runtime::cancel) { Text("取消") }
                        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { runtime.install() }) { Text("下载模型") }
                            offline(runtime)
                        }
                        Detail("各角色共用模型文件，记忆和索引独立。安装后自动建库，计算在本机完成。未安装或建库期间仍可用关键词。移除模型不会删除记忆。")
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryDetail(book: MemoryBook, m: Memory, change: (Memory) -> Unit, delete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val sources by produceState(emptyList<Message>(), m.id) {
        if (m.sources.isNotEmpty()) value = book.messages().filter { it.id in m.sources }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(m.text, { change(m.copy(text = it)) }, Modifier.fillMaxWidth(),
            minLines = 3, maxLines = 8, label = { Text("记忆正文") })
        memoryKinds.chunked(3).forEach { group ->
            Segments(group, group.indexOf(m.kind)) { change(m.copy(kind = group[it])) }
        }
        OutlinedTextField(m.tags, { change(m.copy(tags = it)) }, Modifier.fillMaxWidth(), label = { Text("标签") })
        OutlinedTextField(m.people, { change(m.copy(people = it)) }, Modifier.fillMaxWidth(), label = { Text("涉及人物") })
        OutlinedTextField(m.date, { change(m.copy(date = it)) }, Modifier.fillMaxWidth(), label = { Text("发生时间") })
        Detail("重要程度")
        Segments((1..5).map { it.toString() }, m.importance - 1) { change(m.copy(importance = it + 1)) }
        @Composable fun toggle(label: String, on: Boolean, update: (Boolean) -> Unit) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), fontSize = 14.sp)
                Switch(on, update)
            }
        }
        toggle("固定 · 优先回忆", m.pinned) { change(m.copy(pinned = it)) }
        toggle("锁定 · 模型不能修改", m.locked) { change(m.copy(locked = it)) }
        toggle("有效 · 允许参与对话", m.active) { change(m.copy(active = it)) }
        if (m.id != 0L) {
            Text("来源与修订", fontWeight = FontWeight.SemiBold)
            Detail("记录于 ${day(m.created)}  ·  第 ${m.revision} 版")
            sources.forEach { Detail("#${it.id}  " + (if (it.role == "user") "我" else "角色") + "  ·  " + it.text) }
            if (m.sources.isNotEmpty() && sources.isEmpty()) Detail("暂无可查看的来源消息")
            m.changes.asReversed().forEach { Detail(it) }
            TextButton(onClick = { confirm = true }) { Text("删除记忆", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("删除这条记忆？") },
        text = { Text("记忆和它的索引将被移除。原始聊天仍保留，近期消息中的原文仍可能进入上下文。") },
        confirmButton = { TextButton(onClick = { confirm = false; delete() }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}

private fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

@Composable
private fun ArchivePanel(book: MemoryBook) {
    val scope = rememberCoroutineScope()
    val archive = book.archive
    val state by archive.state.collectAsState()
    val ledger by book.ledger.collectAsState()
    var plan by remember { mutableStateOf<ArchivePlan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf(false) }
    val history by produceState(emptyList<Message>(), book) { value = book.messages() }
    var first by remember(history) { mutableStateOf("1") }
    var last by remember(history) { mutableStateOf(history.size.toString()) }

    fun preview(start: Long, end: Long) {
        preparing = true
        error = null
        scope.launch {
            try { plan = archive.plan(start, end) }
            catch (e: Exception) { error = (e as? ChatError)?.message ?: "无法读取历史" }
            finally { preparing = false }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("从已保存的聊天提取记忆", fontWeight = FontWeight.SemiBold)
        Detail("共 ${history.size} 条，按最早至最新编号。按完整轮次扩展范围，跳过已整理的消息。确认前不会联网。")
        if (history.isNotEmpty() && !state.busy) {
            val a = history.getOrNull((first.toIntOrNull() ?: 0) - 1)
            val b = history.getOrNull((last.toIntOrNull() ?: 0) - 1)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(first, { first = it.filter(Char::isDigit) }, Modifier.weight(1f),
                    label = { Text("起始序号") }, singleLine = true)
                OutlinedTextField(last, { last = it.filter(Char::isDigit) }, Modifier.weight(1f),
                    label = { Text("结束序号") }, singleLine = true)
            }
            if (a != null && b != null) Detail("${day(a.time)}  至  ${day(b.time)}")
            Button(onClick = { preview(a!!.id, b!!.id) }, enabled = !preparing && a != null && b != null && a.id <= b.id) {
                Text("预估本次整理")
            }
            if (ledger.end != 0L) OutlinedButton(onClick = { preview(ledger.start, ledger.end) }, enabled = !preparing) {
                Text("继续未完成的范围")
            }
        }
        if (state.busy || preparing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.text.isNotBlank()) Text(state.text)
        if (state.busy) TextButton(onClick = archive::cancel) { Text("暂停整理") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        HorizontalDivider()
        Text("历史整理用量", fontWeight = FontWeight.SemiBold)
        val all = ledger.receipts
        val reported = all.mapNotNull { it.tokens }
        Detail("已完成 ${all.size} 批  ·  ${all.sumOf { it.changes }} 次写入\n实报 ${reported.sumOf { it.toLong() }} Token（覆盖 ${reported.size} 批）")
        all.lastOrNull()?.let { Detail("上一批  ·  输入 ${it.input ?: "—"}  /  输出 ${it.output ?: "—"}  ·  ${it.latency} ms") }
        Detail("整理使用本角色已保存的连接，另行计费。失败或取消的请求也可能产生费用。退出后可继续未完成批次。")
    }
    plan?.let { p ->
        AlertDialog(onDismissRequest = { plan = null }, title = { Text("确认发送历史？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${p.profile.name} · ${p.profile.model}\n${p.profile.endpoint}\n\n${day(p.first.time)} 至 ${day(p.last.time)}\n${p.count} 条消息 · ${p.calls} 批请求\n基础输入约 ${p.estimate} Token\n${p.price}\n\n以上不含相关记忆和输出。所选对话与相关记忆将提交给此服务。")
            } }, confirmButton = { Button(onClick = { plan = null; archive.start(p) }) { Text("开始整理") } },
            dismissButton = { TextButton(onClick = { plan = null }) { Text("取消") } })
    }
}
