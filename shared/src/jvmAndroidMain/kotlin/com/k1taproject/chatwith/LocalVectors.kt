package com.k1taproject.chatwith

import ai.onnxruntime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.math.sqrt

private class DownloadFailure(val reason: String) : Exception()
const val BUNDLED_MODEL = "ChatWith-BGE-small-zh-v1.5-int8.zip"
private const val REV = "75c43b069aac4d136ba6bc1122f995fedcfd2781"
private const val MODEL = "model_int8.onnx"
private const val VOCAB = "vocab.txt"
private val files = mapOf(
    VOCAB to (109540L to "45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c"),
    MODEL to (23903394L to "b9837c19ce154ff0726d398ee77abbc03a7faf0476c6f93016c84e531be7ebb5")
)

data class VectorState(val label: String, val ready: Boolean = false, val working: Boolean = false, val enabled: Boolean = true)

class LocalVectors(private val directory: File, private val bundled: (() -> InputStream)? = null) : AutoCloseable {
    private val disabled = directory.resolve("disabled")
    private val off = VectorState("已关闭 · 使用关键词", enabled = false)
    internal val version = "$REV/cls-int8-1"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val status = MutableStateFlow(VectorState("未安装 · 使用关键词"))
    val state = status.asStateFlow()
    private var encoder: Encoder? = null
    private var task: Job? = null

    init {
        if (disabled.exists()) status.value = off
        else if (bundled != null) install()
    }

    @Synchronized fun enable(on: Boolean) {
        if (status.value.working || on == status.value.enabled) return
        if (on) {
            if (disabled.exists() && !disabled.delete()) {
                status.value = off.copy(label = "无法保存设置，请重试")
                return
            }
            install()
        } else {
            if (runCatching { directory.mkdirs(); disabled.createNewFile() || disabled.exists() }.getOrDefault(false)) {
                encoder?.close()
                encoder = null
                status.value = off
            } else status.value = status.value.copy(label = "无法保存设置，请重试")
        }
    }

    private fun valid(name: String): Boolean {
        val file = directory.resolve(name)
        if (!file.isFile || file.length() != files.getValue(name).first) return false
        return runCatching { file.inputStream().use { verify(name, it) } }.isSuccess
    }

    // The bundled stream is opened only when an installed file is missing or corrupt.
    fun install(zip: () -> InputStream = checkNotNull(bundled)) = start(zip)
    fun repairOnline() = start(null)

    @Synchronized private fun start(zip: (() -> InputStream)?) {
        if (status.value.working || status.value.ready) return
        status.value = VectorState("正在校验模型…", working = true)
        task = scope.launch {
            try {
                directory.mkdirs()
                if (zip == null) download()
                else {
                    val missing = files.keys.filterNot(::valid).toMutableSet()
                    if (missing.isNotEmpty()) ZipInputStream(zip()).use { stream ->
                        val seen = mutableSetOf<String>()
                        while (missing.isNotEmpty()) {
                            ensureActive()
                            val name = stream.nextEntry?.name ?: error("incomplete")
                            require(name in files && seen.add(name))
                            if (missing.remove(name)) copy(name, stream)
                        }
                    }
                }
                ensureActive()
                val loaded = Encoder(directory)
                synchronized(this@LocalVectors) {
                    if (isActive) {
                        encoder = loaded
                        status.value = VectorState("混合检索已就绪 · 512 维", ready = true)
                    } else loaded.close()
                }
            } catch (_: CancellationException) {
                status.value = VectorState("已取消 · 使用关键词")
            } catch (e: DownloadFailure) {
                status.value = VectorState("下载失败 · " + e.reason + " · 可重试或导入 ZIP")
            } catch (_: Exception) {
                status.value = VectorState("加载或校验失败 · 暂用关键词")
            } catch (_: LinkageError) {
                status.value = VectorState("设备暂不支持推理 · 使用关键词")
            } finally {
                files.keys.forEach { directory.resolve("$it.part").delete() }
            }
        }
    }

    private suspend fun download() {
        val client = OkHttpClient.Builder().followSslRedirects(false)
            .connectTimeout(12, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.MINUTES).build()
        for (name in files.keys) {
            if (valid(name)) continue
            val path = if (name == VOCAB) name else "onnx/$name"
            val errors = mutableListOf<String>()
            val sources = mapOf("huggingface.co" to "Xenova/bge-small-zh-v1.5/resolve/$REV",
                "modelscope.cn" to "models/Xenova/bge-small-zh-v1.5/resolve/master")
            for ((host, base) in sources) {
                currentCoroutineContext().ensureActive()
                status.value = VectorState("正在连接 $host · $name", working = true)
                val url = "https://$host/$base/$path"
                val call = client.newCall(Request.Builder().url(url).build())
                try {
                    suspendCancellableCoroutine<Unit> { continuation ->
                        continuation.invokeOnCancellation { call.cancel() }
                        continuation.resumeWith(runCatching {
                            call.execute().use { response ->
                                if (!response.isSuccessful) throw DownloadFailure("HTTP ${response.code}")
                                copy(name, response.body!!.byteStream(), host)
                            }
                        })
                    }
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = when (e) {
                        is DownloadFailure -> e.reason
                        is java.net.UnknownHostException -> "域名解析失败"
                        is javax.net.ssl.SSLException -> "安全连接失败"
                        is java.io.InterruptedIOException -> "超时"
                        is IllegalArgumentException -> "文件校验失败"
                        else -> "连接或写入中断"
                    }
                    errors.add("$host $reason")
                    if (errors.size == sources.size) throw DownloadFailure(errors.joinToString("，"))
                }
            }
        }
    }

    private fun copy(name: String, input: InputStream, source: String = "正在安装") {
        val tmp = directory.resolve("$name.part")
        tmp.outputStream().buffered().use { out ->
            var bytes = 0L
            val buf = ByteArray(65536)
            val size = files.getValue(name).first
            while (true) {
                val count = input.read(buf)
                if (count < 0) break
                bytes += count
                require(bytes <= size)
                out.write(buf, 0, count)
                if (name == MODEL) status.value = VectorState("$source · " + (bytes * 100 / size) + "%", working = true)
            }
        }
        tmp.inputStream().use { verify(name, it) }
        Files.move(tmp.toPath(), directory.resolve(name).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun verify(name: String, stream: InputStream) {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var bytes = 0L
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            md.update(buffer, 0, n)
            bytes += n
        }
        val (size, hash) = files.getValue(name)
        require(bytes == size && md.digest().joinToString("") { "%02x".format(it) } == hash)
    }

    fun cancel() { task?.cancel() }
    @Synchronized internal fun embed(text: String): FloatArray? = try {
        encoder?.encode(text)
    } catch (_: Exception) {
        encoder?.close()
        encoder = null
        status.value = VectorState("推理失败 · 使用关键词")
        null
    }
    @Synchronized override fun close() {
        scope.cancel()
        encoder?.close()
        encoder = null
    }
}

private class Encoder(root: File) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val vocab = root.resolve(VOCAB).readLines().withIndex().associate { it.value to it.index }
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(2)
        it.setInterOpNumThreads(1)
        env.createSession(root.resolve(MODEL).absolutePath, it)
    }

    // BERT basic tokenization followed by longest-match WordPiece. Reserve CLS and SEP.
    private fun tokens(text: String): LongArray {
        val clean = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}"), "")
        val ids = mutableListOf(101L)
        for (match in Regex("[\\p{IsHan}]|[a-z0-9]+|[^\\s\\p{C}]").findAll(clean)) {
            val word = match.value
            val parts = mutableListOf<Int>()
            var start = 0
            while (start < word.length && word.length <= 100 && parts.size < 254) {
                var end = word.length
                var id: Int? = null
                while (end > start) {
                    id = vocab[(if (start == 0) "" else "##") + word.substring(start, end)]
                    if (id != null) break
                    end--
                }
                if (id == null) break
                parts.add(id)
                start = end
            }
            if (start != word.length) ids.add(100L) else parts.forEach { ids.add(it.toLong()) }
            if (ids.size >= 255) break
        }
        return (ids.take(255) + 102L).toLongArray()
    }

    fun encode(text: String): FloatArray {
        val ids = tokens(text)
        fun tensor(a: LongArray) = OnnxTensor.createTensor(env, LongBuffer.wrap(a), longArrayOf(1, ids.size.toLong()))
        tensor(ids).use { input ->
            tensor(LongArray(ids.size) { 1L }).use { mask ->
                tensor(LongArray(ids.size)).use { types ->
                    session.run(mapOf("input_ids" to input, "attention_mask" to mask, "token_type_ids" to types)).use {
                        val cls = FloatArray(512)
                        (it[0] as OnnxTensor).floatBuffer.get(cls)
                        val norm = sqrt(cls.sumOf { v -> v.toDouble() * v }).toFloat()
                        check(norm > 0 && norm.isFinite())
                        for (i in cls.indices) cls[i] /= norm
                        return cls
                    }
                }
            }
        }
    }

    override fun close() = session.close()
}

internal fun packVector(values: FloatArray): ByteArray =
    ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(values) }.array()

internal fun similarity(query: FloatArray, bytes: ByteArray): Float {
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    var sum = 0f
    for (v in query) sum += buffer.get() * v
    return sum
}
