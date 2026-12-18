package com.k1taproject.chatwith

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import androidx.core.graphics.scale
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private const val SIDE = 192

internal fun readAvatar(resolver: ContentResolver, uri: Uri): String {
    require(uri.scheme == "content")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    bounds.inJustDecodeBounds = false
    bounds.inSampleSize = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > 3 * SIDE) {
        bounds.inSampleSize *= 2
    }
    val bitmap = resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds)!! }
    val matrix = resolver.openInputStream(uri)!!.use {
        val exif = ExifInterface(it)
        Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
        }
    }
    val size = minOf(bitmap.width, bitmap.height)
    val square = Bitmap.createBitmap(bitmap, (bitmap.width - size) / 2, (bitmap.height - size) / 2,
        size, size, matrix, true)
    val thumb = square.scale(SIDE, SIDE)
    val bytes = ByteArrayOutputStream()
    check(thumb.compress(Bitmap.CompressFormat.JPEG, 88, bytes))
    return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
}

@Composable
fun Avatar(name: String, encoded: String?, current: Boolean = false) {
    val image = remember(encoded) {
        encoded?.let {
            val data = Base64.decode(it, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()
        }
    }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(46.dp).clip(CircleShape).background(if (current) colors.primary else colors.surfaceVariant),
        contentAlignment = Alignment.Center) {
        if (image != null) Image(image, "角色头像", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else {
            val initial = if (name.isBlank()) "?" else name.substring(0, name.offsetByCodePoints(0, 1))
            Text(initial, color = if (current) colors.onPrimary else colors.onSurface, fontSize = 18.sp)
        }
    }
}

@Composable
fun AvatarPicker(name: String, avatar: String?, loading: Boolean, onLoading: (Boolean) -> Unit,
                 onChange: (String?) -> Unit) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    var failed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            onLoading(true)
            val result = withContext(Dispatchers.IO) { runCatching { readAvatar(resolver, uri) }.getOrNull() }
            onLoading(false)
            failed = result == null
            if (result != null) onChange(result)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(name, avatar)
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }, enabled = !loading) {
            Text(if (loading) "正在读取…" else if (avatar == null) "选择头像" else "更换头像")
        }
        if (avatar != null) TextButton(onClick = { onChange(null); failed = false }, enabled = !loading) {
            Text("移除头像")
        }
    }
    if (failed) Text("无法读取图片，请重新选择", color = MaterialTheme.colorScheme.error)
}
