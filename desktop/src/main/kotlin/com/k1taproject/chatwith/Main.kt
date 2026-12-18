package com.k1taproject.chatwith

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import java.awt.Dimension
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64

private val logo by lazy {
    val bytes = checkNotNull(DesktopState::class.java.getResourceAsStream("/chatwith.png")).use { it.readBytes() }
    BitmapPainter(Image.makeFromEncoded(bytes).toComposeImageBitmap())
}

fun main() {
    val root = Path.of(System.getenv("LOCALAPPDATA"), "ChatWith")
    WindowsDb(root).use { db ->
        application(exitProcessOnExit = false) {
            val scope = rememberCoroutineScope()
            val state = remember { DesktopState(db, scope) }
            DisposableEffect(state) { onDispose { state.close() } }
            val windowState = rememberWindowState(width = 1120.dp, height = 740.dp)
            Window(onCloseRequest = ::exitApplication, state = windowState, title = "ChatWith", icon = logo,
                undecorated = true, resizable = true) {
                LaunchedEffect(window) { window.minimumSize = Dimension(900, 580) }
                val dark = state.dark ?: isSystemInDarkTheme()
                val ink = Color(0xff202125)
                val paper = Color(0xfff4f4f6)
                val colors = if (dark) darkColorScheme(primary = paper, onPrimary = ink, surface = Color(0xff191a1d),
                    background = Color(0xff191a1d), surfaceVariant = Color(0xff242529), onSurface = paper,
                    onSurfaceVariant = Color(0xffaaaeb8), outlineVariant = Color(0xff36373c))
                else lightColorScheme(primary = ink, onPrimary = Color.White, surface = Color.White,
                    background = Color.White, surfaceVariant = paper, onSurface = ink,
                    onSurfaceVariant = Color(0xff686972), outlineVariant = Color(0xffe5e5e9))
                MaterialTheme(colorScheme = colors) {
                    WindowFrame(windowState, logo, ::exitApplication) {
                        val revision by db.revision.collectAsState()
                        val active = state.active
                        val previews by produceState(emptyMap<Int, Message>(), revision) {
                            value = withContext(Dispatchers.IO) { db.previews() }
                        }
                        key(active.id) {
                            val rows by produceState(emptyList<Message>(), revision) {
                                value = withContext(Dispatchers.IO) { db.all(active.id) }
                            }
                            BoxWithConstraints {
                                val compact = maxWidth < 1080.dp && state.developer
                                Row(Modifier.fillMaxSize()) {
                                    Sidebar(state, previews, dark, Modifier.width(if (compact) 206.dp else 248.dp))
                                    VerticalDivider(color = colors.outlineVariant)
                                    Column(Modifier.weight(1f)) { Conversation(state, active, rows) }
                                    if (state.developer) {
                                        VerticalDivider(color = colors.outlineVariant)
                                        Workbench(state, active, rows, Modifier.width(if (compact) 330.dp else 385.dp))
                                    }
                                }
                                if (state.editor) Editor(state, active, rows, window)
                                ImportDialog(state)
                                state.notice?.let { message ->
                                    AlertDialog(onDismissRequest = { state.notice = null }, text = { Text(message) },
                                        confirmButton = { TextButton(onClick = { state.notice = null }) { Text("知道了") } })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val date = DateTimeFormatter.ofPattern("MM/dd").withZone(ZoneId.systemDefault())
private val time = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
private fun stamp(ms: Long, short: Boolean): String {
    val instant = Instant.ofEpochMilli(ms)
    val today = instant.atZone(date.zone).toLocalDate() == java.time.LocalDate.now()
    return if (today) time.format(instant) else if (short) date.format(instant)
        else date.format(instant) + "  " + time.format(instant)
}

@Composable
internal fun Hint(value: String, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE) {
    Text(value, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp,
        lineHeight = 18.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Portrait(p: Profile) {
    val bitmap = remember(p.avatar) {
        p.avatar?.let { Image.makeFromEncoded(Base64.getDecoder().decode(it)).toComposeImageBitmap() }
    }
    Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap, "角色头像", Modifier.fillMaxSize())
        else Text(if (p.name.isBlank()) "?" else p.name.substring(0, p.name.offsetByCodePoints(0, 1)),
            color = MaterialTheme.colorScheme.onPrimary, fontSize = 16.sp)
    }
}

@Composable
private fun Sidebar(state: DesktopState, previews: Map<Int, Message>, dark: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxHeight().background(c.surfaceVariant).padding(12.dp)) {
        Row(Modifier.fillMaxWidth().height(44.dp).padding(start = 10.dp, end = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("会话", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Hint(state.chats.size.toString(), Modifier.weight(1f).padding(start = 8.dp))
            IconButton(onClick = { state.edit(true) }, enabled = !state.working,
                modifier = Modifier.size(30.dp).background(c.surface, CircleShape)) { Text("＋", fontSize = 19.sp) }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(state.chats.sortedByDescending { previews[it.id]?.id ?: 0 }, key = { it.id }) { chat ->
                val last = previews[chat.id]
                val active = chat === state.active
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(if (active) c.surface else Color.Transparent)
                    .clickable(enabled = !state.working) { state.open(chat) }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Portrait(chat.profile)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(chat.profile.name, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (last != null) Hint(stamp(last.time, true))
                        }
                        Spacer(Modifier.height(4.dp))
                        val preview = when {
                            chat.draft.isNotBlank() -> "[草稿] " + chat.draft
                            last != null -> last.text
                            chat.configured -> "还没有消息"
                            else -> "待配置连接"
                        }
                        Hint(preview.replace('\n', ' '), lines = 1)
                    }
                }
            }
        }
        HorizontalDivider(color = c.outlineVariant)
        Spacer(Modifier.height(8.dp))
        SideAction("↓", "导入角色") { pickImport(state) }
        SideAction(if (dark) "◐" else "◑", if (dark) "浅色模式" else "深色模式") {
            state.dark = !dark
            state.db.dark = !dark
        }
        SideAction("‹ ›", if (state.developer) "关闭工作台" else "开发者工作台") { state.developer = !state.developer }
    }
}

@Composable
private fun SideAction(icon: String, label: String, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = action)
        .padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(icon, Modifier.width(32.dp), fontWeight = FontWeight.Medium, fontSize = 17.sp)
        Text(label, fontSize = 14.sp)
    }
}

@Composable
private fun ColumnScope.Conversation(state: DesktopState, chat: DeskChat, messages: List<Message>) {
    val c = MaterialTheme.colorScheme
    val typing by chat.isTyping.collectAsState()
    Box(Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 16.dp)) {
        Column(Modifier.align(Alignment.Center).padding(horizontal = 50.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(chat.profile.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (typing) Hint("对方正在输入…")
        }
        IconButton(onClick = { state.edit(false) }, modifier = Modifier.align(Alignment.CenterEnd)) {
            Text("•••", fontSize = 16.sp, letterSpacing = 2.sp)
        }
    }
    HorizontalDivider(color = c.outlineVariant)
    val scroll = rememberLazyListState()
    val newest = messages.lastOrNull()?.id
    val follow = remember(newest) { !scroll.canScrollBackward }
    LaunchedEffect(newest) { if (follow && newest != null) scroll.scrollToItem(0) }
    if (messages.isEmpty()) {
        Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Image(logo, null, Modifier.size(64.dp))
            Spacer(Modifier.height(16.dp))
            Text("和" + chat.profile.name + "聊聊", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            if (!chat.configured) {
                Spacer(Modifier.height(6.dp))
                Hint("添加 API 连接后即可发送消息")
                Spacer(Modifier.height(14.dp))
                Button(onClick = { state.edit(false) }) { Text("设置连接") }
            }
        }
    } else {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 26.dp, vertical = 20.dp)) {
            itemsIndexed(messages.asReversed(), key = { _, row -> row.id }) { index, row ->
                val before = messages.getOrNull(messages.lastIndex - index - 1)
                val mine = row.role == "user"
                val showTime = before == null || row.time - before.time >= 300_000
                val align = if (mine) Alignment.End else Alignment.Start
                Column(Modifier.fillMaxWidth().padding(top = if (before?.role == row.role) 4.dp else 13.dp),
                    horizontalAlignment = align) {
                    if (showTime) Hint(stamp(row.time, false), Modifier.align(Alignment.CenterHorizontally).padding(10.dp))
                    Surface(modifier = Modifier.fillMaxWidth(.84f).wrapContentWidth(align),
                        color = if (mine) c.primary else c.surfaceVariant, contentColor = if (mine) c.onPrimary else c.onSurface,
                        shape = RoundedCornerShape(17.dp)) {
                        SelectionContainer { Text(row.text, Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                            fontSize = 15.sp, lineHeight = 23.sp) }
                    }
                }
            }
        }
    }
    chat.error?.let { Text(it, color = c.error, modifier = Modifier.padding(horizontal = 20.dp), fontSize = 13.sp) }
    if (messages.lastOrNull()?.role == "user" && !chat.busy && chat.configured)
        TextButton(onClick = chat::retry, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("重新获取回复") }
    Composer(chat) { state.edit(false) }
}

internal fun sendOnEnter(shift: Boolean, composing: Boolean, recentlyCommitted: Boolean) =
    !shift && !composing && !recentlyCommitted

@Composable
private fun Composer(chat: DeskChat, setup: () -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(chat.draft, TextRange(chat.draft.length))) }
    var committed by remember { mutableLongStateOf(0L) }
    val c = MaterialTheme.colorScheme
    fun submit() {
        if (!chat.configured) setup()
        else if (chat.draft.isNotBlank()) { chat.send(); field = TextFieldValue() }
    }
    Row(Modifier.fillMaxWidth().padding(20.dp).background(c.surfaceVariant, RoundedCornerShape(23.dp)).padding(7.dp),
        verticalAlignment = Alignment.Bottom) {
        val value = if (field.text == chat.draft) field else TextFieldValue(chat.draft)
        BasicTextField(value, {
            if (field.composition != null && it.composition == null) committed = System.nanoTime()
            field = it
            chat.editDraft(it.text)
        }, Modifier.weight(1f).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
            .onPreviewKeyEvent { event ->
                if (event.key != Key.Enter && event.key != Key.NumPadEnter || event.type != KeyEventType.KeyDown) false
                else if (value.composition != null) false
                else if (event.isShiftPressed) {
                    val start = value.selection.min
                    val updated = value.text.replaceRange(start, value.selection.max, "\n")
                    field = TextFieldValue(updated, TextRange(start + 1))
                    chat.editDraft(updated)
                    true
                }
                else {
                    if (sendOnEnter(event.isShiftPressed, value.composition != null,
                            System.nanoTime() - committed in 0..80_000_000L)) submit()
                    true
                }
            }, maxLines = 6, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface, fontSize = 15.sp),
            cursorBrush = SolidColor(c.primary), decorationBox = { inner ->
                if (value.text.isEmpty()) Text("发消息…", color = c.onSurfaceVariant, fontSize = 15.sp)
                inner()
            })
        Button(onClick = ::submit, enabled = !chat.configured || chat.draft.isNotBlank(),
            contentPadding = PaddingValues(horizontal = 18.dp), modifier = Modifier.height(40.dp)) {
            Text(if (chat.configured) "发送" else "配置")
        }
    }
}
