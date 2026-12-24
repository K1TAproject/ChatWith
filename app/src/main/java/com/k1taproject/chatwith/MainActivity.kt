package com.k1taproject.chatwith

import android.Manifest
import android.content.Intent
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.work.WorkInfo
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val vm: ChatViewModel by viewModels()

    override fun onStart() {
        super.onStart()
        val app = application as ChatApp
        app.chatIds.forEach { app.store(it).memories.automatic.wake() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra("chatId")) vm.open(intent.getIntExtra("chatId", 0))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.hasExtra("chatId")) vm.open(intent.getIntExtra("chatId", 0))
        enableEdgeToEdge()
        setContent {
            val ink = Color(0xFF202125)
            val white = Color(0xFFF4F4F5)
            val colors = if (isSystemInDarkTheme()) darkColorScheme(
                primary = white, onPrimary = ink, background = Color(0xFF151617),
                surface = Color(0xFF151617), surfaceVariant = Color(0xFF26272B),
                onSurface = white, onSurfaceVariant = Color(0xFFAFB1BA), outlineVariant = Color(0xFF36373B)
            ) else lightColorScheme(
                primary = ink, onPrimary = Color.White, background = Color.White,
                surface = Color.White, surfaceVariant = Color(0xFFF3F3F5),
                onSurface = Color(0xFF18191B), onSurfaceVariant = Color(0xFF686A71), outlineVariant = Color(0xFFE9E9EB)
            )
            MaterialTheme(colorScheme = colors, shapes = Shapes(extraSmall = RoundedCornerShape(13.dp))) {
                Surface(color = colors.background, modifier = Modifier.fillMaxSize()) {
                    ChatWith(vm)
                }
            }
        }
    }
}

@Composable
private fun Action(icon: Int, label: String, action: () -> Unit) {
    IconButton(onClick = action) { Icon(painterResource(icon), label) }
}

@Composable
private fun Header(name: String, back: () -> Unit, typing: Boolean = false,
                   backLabel: String = "返回", action: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 5.dp)) {
        Box(Modifier.align(Alignment.CenterStart)) { Action(R.drawable.cw_back, backLabel, back) }
        Column(Modifier.align(Alignment.Center).padding(horizontal = 70.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (typing) Caption("对方正在输入…")
        }
        Box(Modifier.align(Alignment.CenterEnd)) { action() }
    }
}

@Composable
private fun ChatWith(vm: ChatViewModel) {
    val editor = vm.editor
    val chat = vm.current
    BackHandler(editor != null || vm.listing) {
        if (!vm.saving) {
            if (editor != null) vm.edit(null) else vm.listing = false
        }
    }
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)
    Column(Modifier.fillMaxSize().windowInsetsPadding(insets)) {
        when {
            editor != null -> key(editor.id) { Setup(vm, editor) }
            vm.listing -> ChatList(vm)
            else -> key(chat.id) {
                val typing by chat.isTyping.collectAsStateWithLifecycle()
                Header(chat.profile.name, { vm.listing = true }, typing, "会话列表") {
                    Action(R.drawable.cw_more, "设置") { vm.edit(chat) }
                }
                Conversation(chat) { vm.edit(chat) }
            }
        }
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
private val date = DateTimeFormatter.ofPattern("M月d日").withZone(ZoneId.systemDefault())

private fun timestamp(time: Long, compact: Boolean = false): String {
    val instant = Instant.ofEpochMilli(time)
    val today = instant.atZone(clock.zone).toLocalDate() == java.time.LocalDate.now(clock.zone)
    return when {
        today -> clock.format(instant)
        compact -> date.format(instant)
        else -> date.format(instant) + "  " + clock.format(instant)
    }
}

@Composable
private fun ChatList(vm: ChatViewModel) {
    val previews by vm.previews.collectAsStateWithLifecycle(emptyList())
    val latest = remember(previews) { previews.associateBy { it.chatId } }
    Header("会话", { vm.listing = false }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ImportRole(vm)
            Action(R.drawable.cw_add, "新建角色", vm::create)
        }
    }
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxWidth()) {
        itemsIndexed(vm.chats.sortedByDescending { latest[it.id]?.id ?: 0L }, key = { _, c -> c.id }) { index, chat ->
            val last = latest[chat.id]
            val name = chat.profile.name
            val current = chat == vm.current
            if (index > 0) HorizontalDivider(Modifier.padding(start = 76.dp, end = 16.dp), color = colors.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { vm.open(chat.id) }.padding(start = 17.dp, top = 20.dp, bottom = 20.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Avatar(name, chat.profile.avatar, current)
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(1f, fill = false), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (current) Caption("  当前")
                            }
                            if (last != null) Caption(timestamp(last.time, true))
                        }
                        Spacer(Modifier.height(4.dp))
                        val preview = when {
                            chat.draft.isNotBlank() -> "[草稿] " + chat.draft
                            last != null -> last.text
                            !chat.configured -> "尚未配置 API"
                            else -> "还没有消息"
                        }
                        Text(preview.replace('\n', ' '), fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                    }
                }
                Action(R.drawable.cw_more, "管理$name") { vm.edit(chat) }
            }
        }
    }
}

@Composable
private fun ColumnScope.Conversation(chat: ChatSession, setup: () -> Unit) {
    val messages by chat.messages.collectAsStateWithLifecycle(emptyList())
    val list = rememberLazyListState()
    val newest = messages.lastOrNull()?.id
    val follow = remember(newest) { !list.canScrollBackward }
    LaunchedEffect(newest) {
        if (follow && newest != null) list.requestScrollToItem(0)
    }
    if (messages.isEmpty()) {
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            if (chat.configured) Caption("和${chat.profile.name}聊聊")
            else TextButton(onClick = setup) { Text("设置 API 连接") }
        }
    } else LazyColumn(state = list, reverseLayout = true, modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 17.dp, vertical = 14.dp), verticalArrangement = Arrangement.Bottom) {
        itemsIndexed(messages.asReversed(), key = { _, m -> m.id }) { index, item ->
            val mine = item.role == "user"
            val pos = messages.lastIndex - index
            val prev = messages.getOrNull(pos - 1)
            val next = messages.getOrNull(pos + 1)
            val stamp = prev == null || item.time - prev.time >= 300_000
            val joined = !stamp && prev?.role == item.role
            val continues = next != null && next.role == item.role && next.time - item.time < 300_000
            val top = if (joined) 6.dp else 21.dp
            val bottom = if (continues) 6.dp else 21.dp
            val alignment = if (mine) Alignment.End else Alignment.Start
            Column(Modifier.fillMaxWidth(), horizontalAlignment = alignment) {
                if (pos > 0) Spacer(Modifier.height(if (joined) 4.dp else 17.dp))
                if (stamp) Box(Modifier.fillMaxWidth().padding(bottom = 15.dp), contentAlignment = Alignment.Center) {
                    Caption(timestamp(item.time))
                }
                Surface(color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(0.85f).wrapContentWidth(alignment),
                    shape = if (mine) RoundedCornerShape(21.dp, top, bottom, 21.dp)
                        else RoundedCornerShape(top, 21.dp, 21.dp, bottom)) {
                    Text(item.text, Modifier.padding(horizontal = 15.dp, vertical = 9.dp), fontSize = 16.sp, lineHeight = 24.sp)
                }
            }
        }
    }
    chat.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
    if (!chat.busy && chat.configured && messages.lastOrNull()?.role == "user") {
        TextButton(onClick = chat::retry, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("重新获取回复")
        }
    }
    Composer(chat, setup)
}

@Composable
private fun Composer(chat: ChatSession, setup: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var emoji by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(TextFieldValue(chat.draft, TextRange(chat.draft.length))) }
    val field = if (value.text == chat.draft) value else TextFieldValue(chat.draft, TextRange(chat.draft.length))
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(emoji) { emoji = false }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
        .background(colors.surfaceVariant, RoundedCornerShape(27.dp)).padding(3.dp),
        verticalAlignment = Alignment.Bottom) {
        Action(R.drawable.cw_smile, "表情") {
            emoji = !emoji
            if (emoji) keyboard?.hide()
        }
        BasicTextField(field, { value = it; chat.editDraft(it.text); emoji = false },
            Modifier.weight(1f).heightIn(min = 48.dp), maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner ->
                Box(Modifier.padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (field.text.isEmpty()) Text("发消息…", color = colors.onSurfaceVariant)
                    inner()
                }
            })
        val canSend = chat.draft.isNotBlank() || !chat.configured
        IconButton(onClick = {
            emoji = false
            if (chat.configured) { chat.send(); value = TextFieldValue() } else setup()
        }, enabled = canSend) {
            Box(Modifier.size(40.dp).background(if (canSend) colors.primary else colors.onSurface.copy(alpha = 0.09f),
                CircleShape), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.cw_send), if (chat.configured) "发送" else "配置",
                    tint = if (canSend) colors.onPrimary else colors.onSurfaceVariant)
            }
        }
    }
    if (emoji) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        listOf("😊", "😂", "🙃", "🥹", "🤔", "🌙").forEach { face ->
            IconButton(onClick = {
                val start = field.selection.min
                val text = field.text.replaceRange(start, field.selection.max, face)
                value = TextFieldValue(text, TextRange(start + face.length))
                chat.editDraft(text)
            }) { Text(face, fontSize = 21.sp) }
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun Fold(title: String, hint: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 15.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (!expanded) Caption(hint)
            Spacer(Modifier.width(12.dp))
            Caption(if (expanded) "收起  −" else "展开  ＋")
        }
        if (expanded) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}

@Composable
private fun UsagePanel(chat: ChatSession) {
    val usage by chat.usage.collectAsStateWithLifecycle(null)
    val latest by chat.lastReply.collectAsStateWithLifecycle(null)
    val stats = usage ?: return
    Panel("回复统计") {
        if (stats.calls == 0L) Caption("还没有可统计的回复")
        else {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(15.dp))
                .padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("回复轮数" to stats.calls.toString(), "平均耗时" to "${stats.averageMs?.toLong()} ms",
                    "累计 Token" to (stats.tokens?.toString() ?: "—")).forEach { (label, value) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(value, fontWeight = FontWeight.SemiBold)
                        Caption(label)
                    }
                }
            }
            val rate = stats.hitRate?.let { "%.1f%%".format(it) } ?: "暂无数据"
            Fold("用量明细", "缓存命中 $rate") {
                Caption("总量覆盖 ${stats.reported}/${stats.calls} 轮 · 缓存覆盖 ${stats.cacheCalls}/${stats.calls} 轮")
                if (stats.cacheCalls > 0) Caption("累计命中 ${stats.hits} / ${stats.hits + stats.misses} 输入 Token · $rate")
                else Caption("暂无可计算命中率的缓存数据")
                latest?.let { reply ->
                    HorizontalDivider()
                    Text("上次回复 · ${reply.latencyMs} ms", style = MaterialTheme.typography.bodyMedium)
                    val d = reply.detail
                    fun count(value: Int?) = value?.toString() ?: "未返回"
                    Caption("输入 ${count(d?.inputTokens)} · 输出 ${count(d?.outputTokens)} · 总计 ${count(reply.tokens)}")
                    Caption("缓存命中 ${count(d?.cacheHit)} · 未命中 ${count(d?.cacheMiss)}")
                    val estimated = d?.estimatedInput
                    val budget = d?.inputBudget
                    if (estimated != null && budget != null) {
                        val ratio = estimated.toFloat() / budget
                        Caption("本地预估 $estimated / $budget Token · 预算占用 ${"%.1f%%".format(100 * ratio)}")
                        LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                    }
                    d?.offPeakYuan?.let {
                        Caption("DeepSeek 参考费用 · 空闲 ¥%.8f / 高峰 ¥%.8f".format(it, it * 2))
                    }
                }
                Caption("只统计已送达的回复。取消或失败的请求也可能计费，以服务商账单为准。")
            }
        }
    }
}

@Composable
private fun Setup(vm: ChatViewModel, chat: ChatSession) {
    val creating = chat !in vm.chats
    var library by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf(chat.profile) }
    var key by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var budget by remember { mutableStateOf(profile.budget.toString()) }
    var loadingAvatar by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var copy by remember { mutableStateOf<ChatSession?>(null) }
    var menu by remember { mutableStateOf(false) }
    val sources = vm.chats.filter { it != chat && it.configured }
    fun save(enter: Boolean) {
        val value = budget.toIntOrNull()
        if (value == null || value <= 0) {
            vm.error = "请输入有效的正整数 Token 预算"
            return
        }
        vm.save(profile.copy(name = profile.name.trim(), budget = value), key, remove, copy, enter)
    }
    if (library) {
        BackHandler { library = false }
        MemoryPage(chat.memories, chat.profile.name, { library = false }) { runtime ->
            val resolver = LocalContext.current.contentResolver
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) runtime.install(zip = { resolver.openInputStream(uri)!! })
            }
            OutlinedButton(onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed")) }) {
                Text("导入 ZIP")
            }
        }
        return
    }
    Header(if (creating) "新建角色" else "角色设置", { if (!vm.saving) vm.edit(null) }) {
        TextButton(onClick = { save(false) }, enabled = !vm.saving && !loadingAvatar) { Text("保存") }
    }
    if (vm.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)) {
        if (!creating) {
            Caption("ChatWith v${BuildConfig.VERSION_NAME}  ·  Android (${BuildConfig.VERSION_CODE})")
            UsagePanel(chat)
        }
        Panel("聊天对象") {
            AvatarPicker(profile.name, profile.avatar, loadingAvatar, { loadingAvatar = it }) {
                profile = profile.copy(avatar = it)
            }
            OutlinedTextField(profile.name, { profile = profile.copy(name = it) },
                Modifier.fillMaxWidth(), label = { Text("昵称") }, singleLine = true)
            Fold("性格与说话习惯", "${profile.persona.length} 字") {
                OutlinedTextField(profile.persona, { profile = profile.copy(persona = it) },
                    Modifier.fillMaxWidth(), placeholder = { Text("描述角色的性格、语气和表达习惯") },
                    minLines = 4, maxLines = 9)
            }
            Fold("手写记忆", if (profile.memory.isBlank()) "可选" else "${profile.memory.length} 字") {
                OutlinedTextField(profile.memory, { profile = profile.copy(memory = it) },
                    Modifier.fillMaxWidth(), placeholder = { Text("比如，我周六要去取胶卷") },
                    minLines = 4, maxLines = 9)
            }
            if (!creating) OutlinedButton(onClick = { library = true }, modifier = Modifier.fillMaxWidth()) {
                Text("记忆库 · 整理历史与语义检索")
            }
        }
        Panel("API 连接") {
            Caption("手机直连所选服务，发送本角色的设定、记忆和预算内的近期消息。更换服务会沿用本角色历史。")
            if (sources.isNotEmpty()) Box {
                OutlinedButton(onClick = { menu = true }) {
                    Text(copy?.let { "复制自${it.profile.name} · 更改" } ?: "从已有角色复制连接")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    sources.forEach { source ->
                        DropdownMenuItem(text = {
                            Column {
                                Text(source.profile.name)
                                Caption("${source.profile.chatUrl()?.host} · ${source.profile.model}")
                            }
                        }, onClick = {
                            copy = source
                            menu = false
                            key = ""
                            remove = false
                            profile = profile.copy(endpoint = source.profile.endpoint, model = source.profile.model)
                        })
                    }
                    if (copy != null) DropdownMenuItem(text = { Text("使用独立配置") }, onClick = {
                        copy = null
                        menu = false
                        profile = profile.copy(endpoint = chat.profile.endpoint, model = chat.profile.model)
                    })
                }
            }
            if (copy != null) {
                Text(profile.endpoint)
                Text(profile.model)
                Caption("保存时一并复制密钥。之后两个角色的配置可独立修改。")
            } else {
                OutlinedTextField(profile.endpoint, { profile = profile.copy(endpoint = it.trim()) },
                    Modifier.fillMaxWidth(), label = { Text("接口地址 · HTTPS") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(profile.model, { profile = profile.copy(model = it.trim()) },
                    Modifier.fillMaxWidth(), label = { Text("模型名称") }, singleLine = true)
                OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), enabled = !remove,
                    label = { Text(if (chat.configured) "API Key · 留空保留原密钥" else "API Key") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                if (chat.configured) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(remove, { remove = it })
                        Text("保存时删除密钥")
                    }
                }
            }
        }
        Panel("上下文") {
            OutlinedTextField(budget, { budget = it.filter { c -> c in '0'..'9' } },
                Modifier.fillMaxWidth(), singleLine = true, label = { Text("输入软预算 · Token") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Caption("本机估算每轮输入，优先保留设定、记忆和本轮消息。超出时减少历史，不删除聊天记录。请为模型输出留出空间。")
        }
        Button(onClick = { save(true) }, modifier = Modifier.fillMaxWidth().height(50.dp),
            enabled = !vm.saving && !loadingAvatar, shape = RoundedCornerShape(14.dp)) {
            Text(if (creating) "创建并进入聊天" else "保存并进入聊天")
        }
        if (!creating) {
            ExportRole(chat)
            ProbePanel(chat, unchanged = profile == chat.profile && budget.toIntOrNull() == profile.budget && key.isBlank() && !remove && copy == null)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { confirm = true }, enabled = !chat.busy && !vm.saving) {
                    Text("清空本会话记录")
                }
                TextButton(onClick = { deleting = true }, enabled = !vm.saving) {
                    Text("删除角色", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        title = { Text("删除角色「${chat.profile.name}」？") },
        text = {
            Text("将永久删除该角色的头像、设定、记忆、API 配置、聊天和统计，并取消后台测试。此操作无法撤销。" +
                if (vm.chats.size == 1) "删除后将创建一个未配置的新会话。" else "其他角色不受影响。")
        },
        confirmButton = { TextButton(onClick = { deleting = false; vm.delete(chat) }) {
            Text("确认删除", color = MaterialTheme.colorScheme.error)
        } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("清空与${chat.profile.name}的聊天记录？") },
        text = { Text("聊天和统计将被清空，记忆库、手写记忆和配置会保留。记忆可能包含对话内容，需另行删除。此操作无法撤销。") },
        confirmButton = { TextButton(onClick = { chat.clear(); confirm = false }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}

@Composable
private fun ProbePanel(vm: ChatSession, unchanged: Boolean) {
    val context = LocalContext.current
    val jobs by vm.work.collectAsStateWithLifecycle(emptyList())
    val job = jobs.firstOrNull { !it.state.isFinished } ?: jobs.lastOrNull()
    var remote by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) vm.schedule(remote) else vm.error = "请在系统设置中开启通知权限"
    }
    fun start(useModel: Boolean) {
        remote = useModel
        if (Build.VERSION.SDK_INT >= 33 && !context.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else vm.schedule(useModel)
    }
    Panel("后台测试") {
        Caption("仅执行一次。点选后可锁屏，约 1 分钟后由系统调度，省电模式下可能延迟。模型测试会使用已保存的配置并消耗额度。")
        if (job != null && !job.state.isFinished) {
            Text(if (job.state == WorkInfo.State.RUNNING) "测试执行中…" else
                if ("model" in job.tags) "等待网络和系统调度" else "等待本地通知")
            if (job.state == WorkInfo.State.ENQUEUED)
                TextButton(onClick = { vm.cancel() }) { Text("取消测试") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { start(false) }, enabled = !vm.busy) { Text("本地通知") }
                OutlinedButton(onClick = { start(true) }, enabled = !vm.busy && vm.configured && unchanged) {
                    Text("模型发消息")
                }
            }
            if (job != null) Caption(job.outputData.getString("result") ?: "上次测试已取消或中断")
        }
    }
}
