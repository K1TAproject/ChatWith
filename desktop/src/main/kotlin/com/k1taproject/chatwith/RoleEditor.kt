package com.k1taproject.chatwith

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO

private fun pick(title: String, save: Boolean = false, owner: Frame? = null): File? {
    val dialog = FileDialog(owner, title, if (save) FileDialog.SAVE else FileDialog.LOAD)
    if (save) dialog.file = "ChatWith.json"
    return try {
        dialog.isVisible = true
        dialog.files.firstOrNull()
    } finally { dialog.dispose() }
}

internal fun avatar(bytes: ByteArray, importing: Boolean): String {
    ImageIO.createImageInputStream(bytes.inputStream()).use { stream ->
        val reader = ImageIO.getImageReaders(stream).asSequence().first()
        try {
            reader.input = stream
            val w = reader.getWidth(0)
            val h = reader.getHeight(0)
            if (importing) require(w == 192 && h == 192)
            val step = (maxOf(w, h) / 576).coerceAtLeast(1)
            val image = reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) })
            val side = minOf(image.width, image.height)
            val square = image.getSubimage((image.width - side) / 2, (image.height - side) / 2, side, side)
            val thumb = BufferedImage(192, 192, BufferedImage.TYPE_INT_RGB)
            val graphics = thumb.createGraphics()
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            graphics.drawImage(square, 0, 0, 192, 192, null)
            graphics.dispose()
            val out = ByteArrayOutputStream()
            ImageIO.write(thumb, "jpeg", out)
            return Base64.getEncoder().encodeToString(out.toByteArray())
        } finally { reader.dispose() }
    }
}

internal fun pickImport(state: DesktopState) {
    val file = pick("导入 ChatWith 角色") ?: return
    state.run {
        state.importing = withContext(Dispatchers.IO) {
            file.inputStream().use { input -> Transfer.read(input) { avatar(it, true); true } }
        }
    }
}

@Composable
internal fun ImportDialog(state: DesktopState) {
    val data = state.importing ?: return
    val names = state.chats.map { it.profile.name }
    var name by remember(data) { mutableStateOf(data.uniqueName(names)) }
    AlertDialog(onDismissRequest = { if (!state.working) state.importing = null },
        title = { Text("导入为独立副本") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(data.overview())
                Hint(if (data.profile.name in names) "已有同名角色，已建议新昵称。原会话不变。" else "导入后需自行配置连接，不会自动请求模型。")
                OutlinedTextField(name, { name = it }, label = { Text("新角色昵称") }, singleLine = true,
                    isError = name.trim() in names)
            }
        }, confirmButton = {
            Button(enabled = !state.working && name.isNotBlank() && name.trim() !in names,
                onClick = { state.importRole(data, name) }) { Text("创建副本") }
        }, dismissButton = { TextButton(onClick = { state.importing = null }, enabled = !state.working) { Text("取消") } })
}

@Composable
private fun Expand(label: String, value: String, update: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))) {
        Row(Modifier.fillMaxWidth().clickable { show = !show }.padding(14.dp)) {
            Text(label, Modifier.weight(1f), fontSize = 14.sp)
            Hint(if (show) "收起  −" else "${value.length} 字    ＋")
        }
        if (show) OutlinedTextField(value, update, Modifier.fillMaxWidth().padding(10.dp), minLines = 4, maxLines = 8)
    }
}

@Composable
internal fun Editor(state: DesktopState, target: DeskChat, rows: List<Message>, owner: Frame) {
    val creating = state.creating
    var p by remember { mutableStateOf(if (creating) Profile(name = "", persona = "") else target.profile) }
    var budget by remember { mutableStateOf(p.budget.toString()) }
    var key by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<DeskChat?>(null) }
    var confirm by remember { mutableStateOf("") }
    var library by remember { mutableStateOf(false) }
    val sources = state.chats.filter { it.configured && (creating || it != target) }
    fun dismiss() { if (!state.working) state.editor = false }
    Dialog(onDismissRequest = { if (library) library = false else dismiss() }) {
        if (library) {
            Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.width(560.dp).fillMaxHeight(.92f)) {
                MemoryPage(target.engine.memories, target.profile.name, { library = false }) { runtime ->
                    OutlinedButton(onClick = {
                        val file = pick("导入 BGE 模型 ZIP", owner = owner)
                        if (file != null) runtime.install(zip = { file.inputStream() })
                    }) { Text("导入 ZIP") }
                }
            }
            return@Dialog
        }
        Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.width(490.dp).fillMaxHeight(.9f)) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (creating) "新建角色" else "角色设置", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                    TextButton(onClick = ::dismiss) { Text("取消") }
                    Button(onClick = {
                        val b = budget.toIntOrNull() ?: 0
                        state.save(p.copy(name = p.name.trim(), budget = b), key, remove, source)
                    }, enabled = !state.working) { Text("保存") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!creating) {
                        val version = remember {
                            state.javaClass.getResourceAsStream("/chatwith-version.txt")!!.bufferedReader().use { it.readText().trim() }
                        }
                        Hint("ChatWith v$version  ·  Windows x64")
                        val stats = usage(rows)
                        Hint("${stats.calls} 轮回复    平均 ${stats.averageMs?.toLong() ?: "—"} ms    ${stats.tokens ?: "—"} Token")
                        Hint("累计缓存命中 ${stats.hitRate?.let { "%.1f%%".format(it) } ?: "暂无数据"}    ·    覆盖 ${stats.cacheCalls} 轮")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Portrait(p)
                        TextButton(onClick = {
                            val file = pick("选择头像", owner = owner)
                            if (file != null) state.run {
                                val image = withContext(Dispatchers.IO) {
                                    require(file.length() in 1..32_000_000L)
                                    avatar(file.readBytes(), false)
                                }
                                p = p.copy(avatar = image)
                            }
                        }) { Text(if (p.avatar == null) "选择头像" else "更换头像") }
                        if (p.avatar != null) TextButton(onClick = { p = p.copy(avatar = null) }) { Text("移除") }
                    }
                    OutlinedTextField(p.name, { p = p.copy(name = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("昵称") })
                    Expand("性格与说话习惯", p.persona) { p = p.copy(persona = it) }
                    Expand("手写记忆", p.memory) { p = p.copy(memory = it) }
                    if (!creating) OutlinedButton(onClick = { library = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("记忆库 · 整理历史与语义检索")
                    }
                    Text("API 连接", fontWeight = FontWeight.SemiBold)
                    if (sources.isNotEmpty()) Box {
                        TextButton(onClick = { menu = true }) { Text(source?.let { "复制自 " + it.profile.name } ?: "从已有角色复制连接") }
                        DropdownMenu(menu, { menu = false }) {
                            sources.forEach { other ->
                                DropdownMenuItem(text = { Text(other.profile.name) }, onClick = {
                                    source = other
                                    key = ""
                                    remove = false
                                    menu = false
                                    p = p.copy(endpoint = other.profile.endpoint, model = other.profile.model)
                                })
                            }
                            DropdownMenuItem(text = { Text("独立配置") }, onClick = {
                                source = null
                                val base = if (creating) Profile() else target.profile
                                p = p.copy(endpoint = base.endpoint, model = base.model)
                                menu = false
                            })
                        }
                    }
                    if (source == null) {
                        OutlinedTextField(p.endpoint, { p = p.copy(endpoint = it.trim()) }, Modifier.fillMaxWidth(),
                            label = { Text("接口地址 · HTTPS") }, singleLine = true)
                        OutlinedTextField(p.model, { p = p.copy(model = it.trim()) }, Modifier.fillMaxWidth(),
                            label = { Text("模型名称") }, singleLine = true)
                        val hasKey = !creating && target.configured
                        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), enabled = !remove,
                            visualTransformation = PasswordVisualTransformation(), singleLine = true,
                            label = { Text(if (hasKey) "API Key · 留空保留" else "API Key") })
                        if (hasKey) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(remove, { remove = it })
                            Text("保存时移除密钥")
                        }
                    } else Hint("${p.endpoint} · ${p.model}\n保存时复制连接与密钥，之后独立管理。")
                    OutlinedTextField(budget, { budget = it.filter { ch -> ch.isDigit() } }, Modifier.fillMaxWidth(),
                        label = { Text("输入软预算 · Token") }, singleLine = true)
                    Hint("请求会携带角色设定、手写记忆和预算内的近期消息。请仅使用可信的服务。")
                    if (!creating) {
                        TextButton(onClick = { confirm = "导出角色" }) { Text("导出已保存的角色与聊天记录") }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { confirm = "清空记录" }, enabled = !target.busy) { Text("清空记录") }
                            TextButton(onClick = { confirm = "删除角色" }) { Text("删除角色", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
        if (confirm.isNotEmpty()) AlertDialog(onDismissRequest = { confirm = "" }, title = { Text(confirm) },
            text = { Text(when (confirm) {
                "导出角色" -> PRIVACY_WARNING
                "删除角色" -> "永久删除该角色的资料、凭据、聊天与统计。无法撤销。"
                else -> "清空聊天与统计，记忆库和配置会保留。记忆可能包含对话内容，需另行删除。此操作无法撤销。"
            }) }, confirmButton = {
                Button(enabled = !state.working, onClick = {
                    if (confirm == "导出角色") {
                        val file = pick("导出已保存的角色", true, owner)
                        if (file != null) state.run {
                            val bytes = target.engine.exportRole()
                            withContext(Dispatchers.IO) { file.writeBytes(bytes) }
                            state.notice = "角色已导出"
                        }
                    } else state.erase(confirm == "删除角色")
                    confirm = ""
                }) { Text("确认") }
            }, dismissButton = { TextButton(onClick = { confirm = "" }) { Text("取消") } })
    }
}
