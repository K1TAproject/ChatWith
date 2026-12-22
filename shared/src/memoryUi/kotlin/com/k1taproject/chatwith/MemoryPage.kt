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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("启用语义检索", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            Switch(state.enabled, { on -> scope.launch(kotlinx.coroutines.Dispatchers.IO) { runtime.enable(on) } },
                                enabled = !state.working)
                        }
                        Text("BGE-small-zh-v1.5", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Detail("内置中文模型  ·  INT8  ·  约 23 MiB\nBAAI · MIT  /  Xenova ONNX")
                        Text(state.label)
                        val valid = records.filter { it.active && !it.deleted }
                        val done = valid.count { !book.needsIndex(it) }
                        if (state.ready) {
                            Detail("已建立索引  $done / ${valid.size} 条")
                            if (done < valid.size) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else if (done > 0) OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching { book.rebuildIndex() }.onFailure { error = "重建索引失败，请重试" }
                                }
                            }) { Text("重建当前角色索引") }
                        } else if (state.working) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            TextButton(onClick = runtime::cancel) { Text("取消") }
                        } else if (state.enabled) {
                            Button(onClick = { runtime.install() }) { Text("重试内置模型") }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { runtime.repairOnline() }) { Text("联网修复") }
                                offline(runtime)
                            }
                        }
                        Detail("本机所有角色共用此开关和模型，各自保存记忆和索引。检索在本机完成，无需联网。关闭或模型不可用时仍可用关键词检索。")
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
            m.proof?.let { proof ->
                Detail("${proof.subject} · ${proof.type} · " + if (proof.confirmed) "有明确依据" else "未确认")
                if (proof.related.isNotEmpty()) Detail("依据记忆  " + proof.related.joinToString { "#$it" })
                if (proof.similar.isNotEmpty()) Detail("疑似重复  " + proof.similar.joinToString { "#$it" })
            }
            sources.forEach { Detail("#${it.id}  " + (if (it.role == "user") "我" else "角色") + "  ·  " + it.text) }
            if (sources.size < m.sources.size) Detail("部分来源聊天已清空，原文不可用")
            m.history.asReversed().forEach { entry ->
                HorizontalDivider()
                Detail("v${entry.version} · ${entry.op} · ${entry.kind} · ${stamp(entry.at)}")
                entry.proof?.let { Detail("${it.subject} · ${it.type}" + if (it.confirmed) "" else " · 未确认") }
                Text(entry.reason, fontSize = 14.sp)
                if (entry.before != null && entry.before != entry.after) Detail("原先  ${entry.before}")
                Detail((if (entry.active) "修订后  " else "失效  ") + entry.after)
                if (entry.sources.isNotEmpty()) Detail("本次依据  " + entry.sources.joinToString { "#$it" })
                val links = entry.related.filterKeys { it != m.id }
                if (links.isNotEmpty()) Detail("关联条目  " + links.entries.joinToString { "#${it.key} v${it.value}" })
            }
            m.changes.asReversed().forEach { Detail(it) }
            TextButton(onClick = { confirm = true }) { Text("删除记忆", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("删除这条记忆？") },
        text = { Text("记忆和它的索引将被移除。原始聊天仍保留，近期消息中的原文仍可能进入上下文。") },
        confirmButton = { TextButton(onClick = { confirm = false; delete() }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}

private fun stamp(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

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
            if (ledger.end != 0L) {
                OutlinedButton(onClick = { preview(ledger.start, ledger.end) }, enabled = !preparing) {
                    Text("继续未完成的范围")
                }
                TextButton(onClick = { scope.launch { book.automatic.abandonManual() } }) {
                    Text("结束手动任务，保留已完成批次")
                }
            }
        }
        if (ledger.conflicts.isNotEmpty()) {
            val issues = ledger.conflicts
            Detail("待修订 ${issues.distinctBy { it.source }.size} 条来源 · ${issues.first().reason}")
            if (!state.busy) {
                val issue = issues.first()
                OutlinedButton(onClick = { preview(issue.source, issue.source) }, enabled = !preparing) {
                    Text("复核来源 #${issue.source} · 预估本轮")
                }
            }
        }
        if (state.busy || preparing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.text.isNotBlank()) Text(state.text)
        if (state.busy) TextButton(onClick = { scope.launch { archive.pause() } }) { Text("暂停整理") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        HorizontalDivider()
        AutomaticPanel(book, ledger, state.busy)
        HorizontalDivider()
        Text("手动整理用量", fontWeight = FontWeight.SemiBold)
        val all = ledger.receipts.filterNot { it.automatic }
        if (all.any { it.estimated }) Detail("另有 ${all.count { it.estimated }} 批仅估算输入输出用量")
        val reported = all.filterNot { it.estimated }.mapNotNull { it.tokens }
        val costs = all.mapNotNull { it.cost }
        if (costs.isNotEmpty()) Detail("空闲参考 ¥%.6f · 覆盖 ${costs.size} 批".format(costs.sum()))
        Detail("已检查 ${all.size} 批 · 其中 ${all.count { it.partial }} 批曾有冲突  ·  ${all.sumOf { it.changes }} 次写入\n实报 ${reported.sumOf { it.toLong() }} Token（覆盖 ${reported.size} 批）")
        all.lastOrNull()?.let { Detail("上一批  ·  输入 ${it.input ?: "—"}  /  输出 ${it.output ?: "—"}  ·  ${it.latency} ms") }
        Detail("整理使用本角色已保存的连接，另行计费。失败或取消的请求也可能产生费用。退出后可继续未完成批次。")
    }
    plan?.let { p ->
        AlertDialog(onDismissRequest = { plan = null }, title = { Text("确认发送历史？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${p.profile.name} · ${p.profile.model}\n${p.profile.endpoint}\n\n${day(p.first.time)} 至 ${day(p.last.time)}\n${p.count} 条消息 · 跳过 ${p.skipped} 条 · ${p.calls} 批请求\n输入约 ${p.estimate} Token\n${p.price}\n\n已包含衔接与候选，不含输出。后续批次可能随记忆更新而变化。所选对话与相关记忆将提交给此服务。")
            } }, confirmButton = { Button(onClick = { plan = null; archive.start(p) }) { Text("开始整理") } },
            dismissButton = { TextButton(onClick = { plan = null }) { Text("取消") } })
    }
}

@Composable
private fun AutomaticPanel(book: MemoryBook, ledger: Ledger, busy: Boolean) {
    val scope = rememberCoroutineScope()
    val policy = ledger.auto
    val status by book.automatic.state.collectAsState()
    var calls by remember(policy.calls) { mutableStateOf(policy.calls.toString()) }
    var tokens by remember(policy.tokens) { mutableStateOf(policy.tokens.toString()) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val valid = (calls.toIntOrNull() ?: 0) in 1..100 && (tokens.toIntOrNull() ?: 0) in 1..1000000
    fun save(on: Boolean) {
        scope.launch {
            error = runCatching {
                book.automatic.configure(on, if (on) calls.toInt() else policy.calls, if (on) tokens.toInt() else policy.tokens)
            }.isFailure
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("自动阶段整理", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Switch(policy.enabled, { if (it) confirm = true else save(false) })
    }
    Detail("使用当前角色已保存的连接，可能额外计费。首次开启不回扫旧聊天。空闲时按增量整理，23:59 起检查当天遗漏。")
    ledger.receipts.lastOrNull { it.at > 0 && !it.partial }?.let { Detail("上次成功  " + stamp(it.at)) }
    if (policy.enabled) {
        Detail("待整理 ${status.pending} 条 · ${status.label}" + if (status.at > 0) "\n预计检查  ${stamp(status.at)}（系统可能推迟）" else "")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(calls, { calls = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f),
                label = { Text("每日请求") }, singleLine = true)
            OutlinedTextField(tokens, { tokens = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f),
                label = { Text("每日 Token") }, singleLine = true)
        }
        if (!valid) Detail("每日请求 1～100 次，Token 1～1,000,000")
        OutlinedButton(onClick = { confirm = true }, enabled = valid && !busy) { Text("确认限额与连接并继续") }
    }
    if (error) Detail("无法保存，请重试")
    val charges = policy.charges
    if (charges.isNotEmpty()) {
        val today = charges.filter { it.day == java.time.LocalDate.now().toString() }
        Detail("今日自动  ${today.size} / ${policy.calls} 次 · ${today.sumOf { it.tokens }} / ${policy.tokens} Token")
        Detail("累计自动  ${charges.size} 次 · ${charges.sumOf { it.tokens.toLong() }} Token（含 ${charges.count { it.estimated }} 次估算或预留）")
        val costs = charges.mapNotNull { it.cost }
        if (costs.isNotEmpty()) Detail("空闲参考 ¥%.6f · 覆盖 ${costs.size} 次".format(costs.sum()))
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("确认自动整理？") },
        text = { Text("会将新增对话、少量衔接和相关记忆发送给本角色已保存的服务。每日最多 $calls 次，预留输入和输出共约 $tokens Token。失败或取消仍可能计费，重新开启会继续处理积压。") },
        confirmButton = { Button(onClick = { confirm = false; save(true) }, enabled = valid) { Text("确认") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}
