package com.k1taproject.chatwith

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
private fun Block(label: String, value: String) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(13.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Hint(label)
        SelectionContainer { Text(value.ifBlank { "（空）" }, fontSize = 13.sp, lineHeight = 20.sp) }
    }
}

@Composable
private fun Budget(request: RequestView) {
    val ratio = request.estimate.toFloat() / request.budget
    Block("预估输入  ·  %.1f%%".format(ratio * 100), "${request.estimate} / ${request.budget} Token")
    LinearProgressIndicator(progress = { ratio }, Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.outlineVariant)
    Block("分段预估", request.segments.entries.joinToString("\n") { "${it.key}    ${it.value}" })
}

@Composable
private fun RecallInfo(view: RecallView) {
    if (view.intent.isNotBlank()) Block("信息需求与指代", view.intent)
    Block("检索 · ${view.mode}", "耗时 ${view.elapsed} ms   ·   已索引 ${view.index}\n注入 ${view.selected.size} 条  ·  约 ${view.tokens} Token")
    Block("实际选入", view.selected.ifEmpty { listOf("无相关记忆") }.joinToString("\n\n"))
    if (view.excluded.isNotEmpty()) Block("未选入 · 最多展示 30 条", view.excluded.joinToString("\n\n"))
}

@Composable
private fun RequestInfo(request: RequestView) {
    Block("模型", request.model)
    Block("合并输入", request.input)
    Block("动态时间", request.clock)
    Block("已选 ${request.selected} / ${request.available} 条历史",
        "排除 ${request.available - request.selected} 条 · ${request.selection}\n" +
            request.parts.drop(1).dropLast(1).joinToString("\n\n"))
    Block("角色设定", request.persona)
    Block("手写记忆", request.memory)
    Block("系统提示词", request.system)
    Block("请求消息结构 · 已脱敏", request.body)
}

@Composable
internal fun Workbench(state: DesktopState, chat: DeskChat, rows: List<Message>, modifier: Modifier) {
    val book = chat.engine.traces!!
    val rounds by book.rounds.collectAsState()
    var selected by remember { mutableStateOf<Long?>(null) }
    var cleared by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var section by remember { mutableIntStateOf(0) }
    var trial by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<RequestView?>(null) }
    var mode by remember { mutableStateOf(RecallMode.HYBRID) }
    val task by chat.engine.memories.archive.state.collectAsState()
    val ledger by chat.engine.memories.ledger.collectAsState()
    LaunchedEffect(chat.id) { chat.engine.memories.load() }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val round = rounds.firstOrNull { it.number == selected } ?: rounds.lastOrNull()
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxHeight().background(c.surfaceVariant).padding(horizontal = 16.dp)) {
        Row(Modifier.height(66.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("开发者工作台", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                book.clear()
                cleared++
                chat.engine.memories.archive.clearEvents()
                selected = null; preview = null; trial = ""; failure = null
            }) { Text("清空") }
            IconButton(onClick = { state.developer = false }) { Text("×", fontSize = 21.sp) }
        }
        Row(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(12.dp)).padding(4.dp)) {
            listOf("请求", "用量", "响应", "记忆", "预览").forEachIndexed { index, label ->
                Box(Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (section == index) c.primary else c.surface)
                    .clickable { section = index }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 13.sp, color = if (section == index) c.onPrimary else c.onSurface)
                }
            }
        }
        if (section != 4) Box(Modifier.fillMaxWidth()) {
            TextButton(onClick = { menu = true }, enabled = rounds.isNotEmpty()) {
                Text(if (round == null) "本次运行暂无请求" else
                    (if (selected == null) "最新 · " else "") + "第 ${round.number} 轮   ${round.state}  ▾", maxLines = 2)
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("跟随最新请求") }, onClick = { selected = null; menu = false })
                rounds.asReversed().forEach { item ->
                    DropdownMenuItem(text = { Text("第 ${item.number} 轮 · ${item.state}") },
                        onClick = { selected = item.number; menu = false })
                }
            }
        }
        key(round?.number.takeIf { section != 4 }, section) {
            val scroll = rememberScrollState()
            Box(Modifier.weight(1f)) {
                Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(top = 8.dp, bottom = 18.dp, end = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (section == 4) {
                        Hint("离线预览 · 合并已发送但未获回复的消息。不会请求模型或写入历史。")
                        OutlinedTextField(trial, { trial = it; preview = null; failure = null }, Modifier.fillMaxWidth(),
                            label = { Text("临时测试消息") }, minLines = 2, maxLines = 6)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            RecallMode.entries.forEach { option ->
                                FilterChip(selected = mode == option, onClick = { mode = option; preview = null; failure = null },
                                    label = { Text(option.label) })
                            }
                        }
                        Button(enabled = trial.isNotBlank(), onClick = {
                            scope.launch {
                                failure = null
                                val input = trial
                                val choice = mode
                                val result = runCatching { chat.engine.preview(input.trim(), choice) }
                                if (trial == input && mode == choice) {
                                    preview = result.getOrNull()
                                    failure = result.exceptionOrNull()?.let { (it as? ChatError)?.message ?: "预览失败" }
                                }
                            }
                        }) { Text("生成离线预览") }
                        failure?.let { Text(it, color = c.error) }
                        preview?.let { Budget(it); it.recall?.let { view -> RecallInfo(view) }; RequestInfo(it) }
                    } else if (section == 3) {
                        val r = round?.request?.recall
                        if (r == null) Hint("暂无实际检索记录。可在「预览」中对比三种模式。") else RecallInfo(r)
                        Block("本轮记忆变化", round?.memoryEvents?.joinToString("\n")?.ifBlank { "无变化" } ?: "—")
                        val manual = ledger.receipts.filterNot { it.automatic }
                        Block("手动整理 · 独立统计", "${task.text}\n已检查 ${manual.size} 批 · ${ledger.conflicts.distinctBy { it.source }.size} 条来源待修订 · 合计 ${manual.sumOf { it.tokens?.toLong() ?: 0L }} Token（含估算）")
                        if (task.events.isNotEmpty()) Block("最近一批", task.events.joinToString("\n"))
                        key(cleared) { StagePanel(chat.engine.memories) }
                    } else if (round == null) {
                        Block("调试记录仅在本次运行保留", "发送消息后可在此查看实际请求、模型响应和气泡队列。也可以在「预览」中离线检查上下文。")
                    } else when (section) {
                        0 -> {
                            Hint("实际请求 · 仅本机内存保留")
                            round.request?.let { RequestInfo(it) } ?: Block("状态", round.state)
                        }
                        1 -> {
                            val request = round.request
                            val previousRound = rounds.getOrNull(rounds.indexOf(round) - 1)
                            val previous = previousRound?.request
                            if (request != null) {
                                Budget(request)
                                if (previous != null) {
                                    val same = commonPrefix(previous, request)
                                    Block("与上一轮的公共前缀", "前 $same 条消息完全相同 · 上轮 ${previous.parts.size} 条，本轮 ${request.parts.size} 条。\n" +
                                        "接口实报命中 · 上轮 ${previousRound.detail?.cacheHit ?: "未返回"}，本轮 ${round.detail?.cacheHit ?: "未返回"}")
                                }
                            }
                            val d = round.detail
                            fun number(n: Number?) = n?.toString() ?: "未返回"
                            Block("接口实报 · ${round.elapsed?.let { "$it ms" } ?: "—"}",
                                "输入 ${number(d?.inputTokens)}   输出 ${number(d?.outputTokens)}   总计 ${number(round.tokens)}\n" +
                                    "命中 ${number(d?.cacheHit)}   未命中 ${number(d?.cacheMiss)}")
                            val stats = usage(rows)
                            Block("累计缓存命中率 · 已送达", (stats.hitRate?.let { "%.1f%%".format(it) } ?: "暂无数据") +
                                "   覆盖 ${stats.cacheCalls} / ${stats.calls} 轮")
                            d?.offPeakYuan?.let { Block("DeepSeek 参考费用", "空闲 ¥%.8f   高峰 ¥%.8f".format(it, it * 2)) }
                        }
                        2 -> {
                            val modes = rounds.mapNotNull { it.parse }
                            Block("本次运行 · 已解析 ${modes.size} 轮",
                                modes.groupingBy { it }.eachCount().map { "${it.key} ${it.value} 次" }.joinToString(" · "))
                            Block("解析与队列", listOfNotNull(round.parse, round.state).joinToString(" · "))
                            round.bubbles.forEachIndexed { i, b -> Block("第 ${i + 1} 条 · ${b.status} · 计划等待 ${b.delay} ms", b.text) }
                            if (round.events.isNotEmpty()) Block("队列变化", round.events.joinToString("\n"))
                            round.raw?.let { Block("原始响应正文 · 已脱敏", it) }
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun StagePanel(book: MemoryBook) {
    val logs by book.archive.traces.collectAsState()
    val status by book.automatic.state.collectAsState()
    val ledger by book.ledger.collectAsState()
    var selected by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<StageTrace?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    HorizontalDivider()
    Block("阶段整理 · 本次运行保留最近 30 批", "待自动整理 ${status.pending} 条 · ${status.label}\n自动累计 ${ledger.auto.charges.size} 次，含预留 ${ledger.auto.charges.sumOf { it.tokens.toLong() }} Token")
    fun showPreview(auto: Boolean) {
        loading = true
        scope.launch {
            val result = runCatching { if (auto) book.archive.previewAutomatic() else book.archive.preview() }
            preview = result.getOrNull()
            error = result.exceptionOrNull()?.let { (it as? ChatError)?.message ?: "预览失败" }
            loading = false
        }
    }
    Button(onClick = { showPreview(false) }, enabled = !loading) { Text("离线预览 · 最早未整理批次") }
    if (ledger.auto.enabled) OutlinedButton(onClick = { showPreview(true) }, enabled = !loading) {
        Text("离线预览 · 自动整理增量")
    }
    error?.let { Hint(it) }
    if (preview != null) TextButton(onClick = { preview = null }) { Text("返回实际整理记录") }
    else if (logs.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { selected++ }, enabled = selected < logs.lastIndex) { Text("较早") }
            Hint("倒数 ${selected + 1} / ${logs.size}")
            TextButton(onClick = { selected-- }, enabled = selected > 0) { Text("较新") }
        }
    }
    val trace = preview ?: logs.getOrNull(logs.lastIndex - selected) ?: return
    Block(trace.reason, trace.range + "\n预计输入 ${trace.estimate} Token\n" + trace.usage)
    Block("只读衔接", trace.context)
    Block("记忆候选与排除依据", trace.candidates)
    Block("整理请求 · 已脱敏", trace.request)
    if (preview == null) {
        Block("模型原始响应 · 已脱敏", trace.response)
        Block("建议操作", trace.actions)
        Block("执行结果与差异", trace.result)
    }
}
