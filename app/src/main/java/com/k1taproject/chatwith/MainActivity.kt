package com.k1taproject.chatwith

import android.Manifest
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
import androidx.compose.foundation.lazy.items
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
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkInfo
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme(
                primary = Color(0xFF98DBC4), onPrimary = Color(0xFF063D32),
                background = Color(0xFF101815), surface = Color(0xFF1D2825)
            ) else lightColorScheme(
                primary = Color(0xFF116351), background = Color(0xFFF2F6F3),
                surface = Color.White, onSurfaceVariant = Color(0xFF53635D)
            )
            MaterialTheme(colorScheme = colors) {
                Surface(color = colors.background, modifier = Modifier.fillMaxSize()) {
                    ChatWith(viewModel())
                }
            }
        }
    }
}

@Composable
private fun ChatWith(vm: ChatViewModel) {
    fun toggle() {
        vm.error = null
        vm.editing = !vm.editing
    }
    BackHandler(enabled = vm.editing) { if (!vm.busy) toggle() }
    val typing by vm.isTyping.collectAsStateWithLifecycle()
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)
    Column(Modifier.fillMaxSize().windowInsetsPadding(insets)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_chat), null, Modifier.size(36.dp), tint = Color.Unspecified)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(if (vm.editing) "ChatWith" else vm.profile.name, maxLines = 1,
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Caption(when {
                    vm.editing -> "技术原型  ·  0.0.3"
                    typing -> "对方正在输入…"
                    vm.configured -> vm.profile.model
                    else -> "尚未配置 API Key"
                })
            }
            TextButton(onClick = ::toggle, enabled = !vm.busy) {
                Text(if (vm.editing) "返回聊天" else "设置")
            }
        }
        if (vm.busy && vm.editing) LinearProgressIndicator(Modifier.fillMaxWidth())
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
        if (vm.editing) Setup(vm) else Conversation(vm)
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun Setup(vm: ChatViewModel) {
    var profile by remember { mutableStateOf(vm.profile) }
    var key by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel("模型连接") {
            Caption("手机直连所填地址。每次请求会发送角色、记忆和最近 20 条消息，请只使用可信服务。")
            OutlinedTextField(profile.endpoint, { profile = profile.copy(endpoint = it.trim()) },
                Modifier.fillMaxWidth(), label = { Text("接口地址 · HTTPS") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(profile.model, { profile = profile.copy(model = it.trim()) },
                Modifier.fillMaxWidth(), label = { Text("模型名称") }, singleLine = true)
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), enabled = !remove,
                label = { Text(if (vm.configured) "API Key · 留空保留原密钥" else "API Key") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            if (vm.configured) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(remove, { remove = it })
                    Text("保存时删除密钥")
                }
            }
        }
        Panel("聊天对象") {
            OutlinedTextField(profile.name, { profile = profile.copy(name = it) },
                Modifier.fillMaxWidth(), label = { Text("昵称") }, singleLine = true)
            OutlinedTextField(profile.persona, { profile = profile.copy(persona = it) },
                Modifier.fillMaxWidth(), label = { Text("性格与说话习惯") }, minLines = 2)
            OutlinedTextField(profile.memory, { profile = profile.copy(memory = it) },
                Modifier.fillMaxWidth(), label = { Text("手写记忆（可选）") },
                placeholder = { Text("比如，我周六要去取胶卷") }, minLines = 2)
            Caption("修改角色或地址会沿用已有聊天。想从头开始，请先清空聊天记录。")
        }
        Button(onClick = { vm.save(profile.copy(name = profile.name.trim()), key, remove) },
            modifier = Modifier.fillMaxWidth().height(50.dp), enabled = !vm.busy) {
            Text("保存并进入聊天")
        }
        ProbePanel(vm, unchanged = profile == vm.profile && key.isBlank() && !remove)
        TextButton(onClick = { confirm = true }, enabled = !vm.busy) {
            Text("清空聊天记录", color = MaterialTheme.colorScheme.error)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("清空所有聊天记录？") }, text = { Text("保留角色、手写记忆和密钥。此操作无法撤销。") },
        confirmButton = { TextButton(onClick = { vm.clear(); confirm = false }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}

@Composable
private fun ProbePanel(vm: ChatViewModel, unchanged: Boolean) {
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

private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

@Composable
private fun ColumnScope.Conversation(vm: ChatViewModel) {
    val messages by vm.messages.collectAsStateWithLifecycle(emptyList())
    val list = rememberLazyListState()
    val canRetry = !vm.busy && vm.configured && messages.lastOrNull()?.role == "user"
    val newest = messages.lastOrNull()?.id
    val follow = remember(newest) { !list.canScrollBackward }
    LaunchedEffect(newest) {
        if (follow && newest != null) list.requestScrollToItem(0)
    }
    if (messages.isEmpty()) {
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(painterResource(R.drawable.ic_chat), null, Modifier.size(64.dp), tint = Color.Unspecified)
            Spacer(Modifier.height(14.dp))
            Text("和${vm.profile.name}聊聊", style = MaterialTheme.typography.titleLarge)
            Caption(if (vm.configured) "发送第一条消息，测试模型连接" else "请先在设置中填写 API Key")
        }
    } else LazyColumn(state = list, reverseLayout = true, modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Bottom)) {
        items(messages.asReversed(), key = { it.id }) { item ->
            val mine = item.role == "user"
            Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                Surface(color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(0.84f).wrapContentWidth(if (mine) Alignment.End else Alignment.Start),
                    shape = RoundedCornerShape(16.dp)) {
                    Text(item.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                }
                Spacer(Modifier.height(4.dp))
                Caption(buildString {
                    append(clock.format(Instant.ofEpochMilli(item.time)))
                    item.latencyMs?.let { append("  ·  $it ms") }
                    item.tokens?.let { append("  ·  $it tokens") }
                })
            }
        }
    }
    if (canRetry) {
        TextButton(onClick = vm::retry, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("重新获取回复")
        }
    }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(vm.draft, vm::editDraft, Modifier.weight(1f), maxLines = 4,
            placeholder = { Text("输入消息") }, shape = RoundedCornerShape(20.dp))
        Button(onClick = { if (vm.configured) vm.send() else vm.editing = true },
            enabled = !vm.configured || vm.draft.isNotBlank()) {
            Text(if (vm.configured) "发送" else "配置")
        }
    }
}
