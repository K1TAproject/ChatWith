package com.k1taproject.chatwith

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ImportRole(vm: ChatViewModel) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var copy by remember { mutableStateOf<RoleCopy?>(null) }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val data = withContext(Dispatchers.IO) {
                    resolver.openInputStream(uri)!!.use { stream ->
                        Transfer.read(stream) { bytes ->
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                            options.outWidth == 192 && options.outHeight == 192 &&
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size) != null
                        }
                    }
                }
                name = data.uniqueName(vm.chats.map { it.profile.name })
                copy = data
            } catch (e: Exception) {
                error = (e as? ChatError)?.message ?: "无法读取文件"
            }
        }
    }
    TextButton(onClick = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
        enabled = !vm.saving) { Text("导入") }
    val data = copy
    if (data != null) {
        val conflict = vm.chats.any { it.profile.name == name.trim() }
        AlertDialog(onDismissRequest = { if (!vm.saving) copy = null }, title = { Text("导入独立副本") },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text(data.overview())
                    Text("不会覆盖原角色。导入后请自行配置连接。")
                    OutlinedTextField(name, { name = it }, label = { Text("新角色昵称") }, singleLine = true,
                        enabled = !vm.saving, isError = conflict)
                    if (conflict) Text("已有同名角色，请修改昵称")
                }
            }, confirmButton = {
                TextButton(enabled = !vm.saving && !conflict && name.isNotBlank(), onClick = {
                    vm.importCopy(data, name.trim()) { result ->
                        copy = null
                        error = result
                    }
                }) { Text("创建副本") }
            }, dismissButton = { TextButton(enabled = !vm.saving, onClick = { copy = null }) { Text("取消") } })
    }
    error?.let { reason ->
        AlertDialog(onDismissRequest = { error = null }, title = { Text("导入失败") }, text = { Text(reason) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("知道了") } })
    }
}

@Composable
fun ExportRole(chat: ChatSession) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            result = try {
                withContext(Dispatchers.IO) {
                    val bytes = chat.export()
                    resolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                }
                "已导出"
            } catch (e: Exception) {
                (e as? ChatError)?.message ?: "导出失败，请检查存储权限"
            } finally {
                busy = false
            }
        }
    }
    TextButton(enabled = !busy, onClick = { confirm = true }) { Text(if (busy) "正在导出…" else "导出角色与聊天记录") }
    result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("导出已保存的角色？") },
        text = { Text(PRIVACY_WARNING) },
        confirmButton = { TextButton(onClick = {
            confirm = false
            picker.launch("ChatWith-${chat.id}.json")
        }) { Text("选择保存位置") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}
