package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File
import java.io.InputStream

class Synthetic(override val id: Int=1, var p: Profile=Profile()): RoleSettings {
    override val version=1L
    override val hasKey=true
    override fun key()="offline-placeholder"
    override fun profile()=p
    override fun save(profile:Profile,newKey:String,removeKey:Boolean) { error("isolated") }
    override fun clear() {}
}

class Scale(val dir: File, val platform:String, val model:()->InputStream) {
    private val log=dir.resolve("$platform.tsv").apply { writeText("") }
    val notes=dir.resolve("notes").readLines()
    val queries=dir.resolve("queries").readLines().map { it.substringAfter('\t') }
    private val mock=ChatApi(OkHttpClient.Builder().addInterceptor {
        Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body("""{"choices":[{"message":{"content":"好"}}]}""".toResponseBody()).build()
    }.build())
    private fun rss() = runCatching {
        File("/proc/self/status").readLines().first { it.startsWith("VmRSS:") }.filter { it.isDigit() }.toLong()*1024
    }.getOrElse { Runtime.getRuntime().let { it.totalMemory()-it.freeMemory() } }
    private fun now()=System.nanoTime()
    private fun elapsed(t:Long)=(now()-t)/1e6
    private fun emit(vararg fields:Any) = log.appendText(fields.joinToString("\t")+"\n")
    suspend fun load(folder:File):LocalVectors {
        val t=now()
        val v=LocalVectors(folder,model)
        val state=withTimeout(120000) { v.state.first { !it.working } }
        check(state.ready) { state.label }
        emit(0,"model",elapsed(t),rss())
        return v
    }
    suspend fun run(n:Int, db:History, vectors:LocalVectors, size:()->Long) {
        val seed=ChatEngine(db,Synthetic(),mock)
        seed.memories.save(Memory(text=notes.first(),created=1797000000000))
        val template=db.readMemories(1).single().data
        seed.memories.stop()
        val rows=(1..n+1).map { i ->
            val text=if(i>n) "备用电池在旧挎包里，橘猫叫大米" else notes[i-1]
            val obj=JSONObject(template).put("id",i).put("text",text).put("active",true)
            obj.getJSONArray("history").getJSONObject(0).put("after",text).put("active",true)
            MemoryRow(i.toLong(),obj.toString(),null)
        }
        db.writeMemories(1,rows)
        emit(n,"base",size(),rss())
        val t=now()
        val engine=ChatEngine(db,Synthetic(),mock,vectors=vectors)
        val book=engine.memories
        suspend fun indexed()=withTimeout(900000L) { book.items.first { list -> list.size>=n && list.none(book::needsIndex) } }
        book.load()
        val chatStart=now()
        engine.appendUser("我先去忙啦")
        val append=elapsed(chatStart)
        val during=engine.preview("午安")
        emit(n,"during",elapsed(chatStart),append,during.recall!!.index)
        indexed()
        book.save(book.items.value.last().copy(active=false))
        emit(n,"index",elapsed(t),size(),rss(),db.readMemories(1).sumOf { it.vector?.size?:0 })
        repeat(11) {
            val st=now()
            check(db.readMemories(1).size==n+1)
            emit(n,"read",elapsed(st),rss())
        }
        db.clear(1)
        for(mode in listOf(RecallMode.WORDS,RecallMode.HYBRID)) {
            for(i in -1 until queries.size) {
                val start=now()
                val v=engine.preview(queries[i.coerceAtLeast(0)],mode)
                val ms=elapsed(start)
                val r=v.recall!!
                check(r.mode==mode.label && r.index=="$n / $n")
                val ids=r.selected.map { it.substringAfter("#").substringBefore(" ").toLong() }
                emit(n,mode.name,ms,i,ids.joinToString(","),r.elapsed,r.tokens,rss())
            }
        }
        val chat=now()
        engine.appendUser("我先去忙啦")
        engine.reply()
        emit(n,"reply",elapsed(chat),db.recent().first().text)
        repeat(5) { i ->
            val st=now()
            book.save(Memory(text="在南湖看鸟，观察记录第"+i+"页留了脚印"))
            val old=indexed().last()
            emit(n,"add",elapsed(st))
            val mod=now()
            book.save(old.copy(text="改在北山寻找松鼠，笔记页码"+i))
            val stale=book.items.value.last().vector?.contentEquals(old.vector)==true
            val latest=indexed().last()
            emit(n,"edit",elapsed(mod),stale || latest.vector!!.contentEquals(old.vector))
        }
        book.rebuildIndex()
        val st=now()
        engine.appendUser("能听见吗")
        val queued=elapsed(st)
        engine.reply()
        emit(n,"rebuildChat",elapsed(st),queued,db.recent().first().text,book.items.value.count(book::needsIndex))
        indexed() // Room must finish its last batch before closing the test DB
        book.stop()
        val broken=LocalVectors(dir.resolve("broken")) { error("simulate model failure") }
        withTimeout(10000) { broken.state.first { !it.working } }
        val fallback=ChatEngine(db,Synthetic(),mock,vectors=broken)
        fallback.appendUser("老相机是谁的")
        fallback.reply()
        emit(n,"fallback",db.recent().first().text)
        fallback.memories.stop()
        broken.close()
        // Reproduce importing/creating an inactive row before first model installation.
        db.writeMemories(1,listOf(MemoryRow((n+1).toLong(),JSONObject(rows.last().data)
            .put("active",false).toString(),null)))
        val inactive=ChatEngine(db,Synthetic(),mock,vectors=vectors)
        val failure=runCatching { inactive.preview(queries.first()) }.exceptionOrNull()
        emit(n,"inactiveNull",failure?.javaClass?.simpleName?:"ok",failure?.stackTrace?.firstOrNull()?:"-")
        inactive.memories.items.first { list -> list.isNotEmpty() && list.none(inactive.memories::needsIndex) }
        inactive.memories.stop()
    }
}
