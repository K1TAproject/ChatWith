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
    var menu by remember { mutableStateOf(false) }
    var section by remember { mutableIntStateOf(0) }
    var trial by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<RequestView?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val round = rounds.firstOrNull { it.number == selected } ?: rounds.lastOrNull()
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxHeight().background(c.surfaceVariant).padding(horizontal = 16.dp)) {
        Row(Modifier.height(66.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("开发者工作台", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { book.clear(); selected = null; preview = null; trial = ""; failure = null }) { Text("清空") }
            IconButton(onClick = { state.developer = false }) { Text("×", fontSize = 21.sp) }
        }
        Row(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(12.dp)).padding(4.dp)) {
            listOf("请求", "用量", "响应", "预览").forEachIndexed { index, label ->
                Box(Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (section == index) c.primary else c.surface)
                    .clickable { section = index }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 13.sp, color = if (section == index) c.onPrimary else c.onSurface)
                }
            }
        }
        if (section != 3) Box(Modifier.fillMaxWidth()) {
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
        key(round?.number.takeIf { section != 3 }, section) {
            val scroll = rememberScrollState()
            Box(Modifier.weight(1f)) {
                Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(top = 8.dp, bottom = 18.dp, end = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (section == 3) {
                        Hint("离线预览 · 合并已发送但未获回复的消息。不会请求模型或写入历史。")
                        OutlinedTextField(trial, { trial = it }, Modifier.fillMaxWidth(),
                            label = { Text("临时测试消息") }, minLines = 2, maxLines = 6)
                        Button(enabled = trial.isNotBlank(), onClick = {
                            scope.launch {
                                failure = null
                                preview = try { chat.engine.preview(trial.trim()) }
                                catch (e: Exception) { failure = (e as? ChatError)?.message ?: "预览失败"; null }
                            }
                        }) { Text("生成离线预览") }
                        failure?.let { Text(it, color = c.error) }
                        preview?.let { Budget(it); RequestInfo(it) }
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
