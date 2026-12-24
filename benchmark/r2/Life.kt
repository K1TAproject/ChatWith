package com.k1taproject.chatwith
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.sql.Connection

fun scripted(block:(String)->String)=ChatApi(OkHttpClient.Builder().addInterceptor{c->
    val content=block(Buffer().also{c.request().body!!.writeTo(it)}.readUtf8())
    val wire=JSONObject().put("choices",listOf(mapOf("message" to mapOf("content" to content)))).toString()
    Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(wire.toResponseBody()).build()
}.build())
suspend fun life(v:LocalVectors)=coroutineScope{
    val dir=output.resolve("snap").apply{check(mkdir())}
    val trajectories=output.resolve("track").readLines().map{JSONObject(it)}.chunked(1000)
    val pool=Dispatchers.IO.limitedParallelism(4)
    for((r,path) in trajectories.withIndex())launch(pool){
        val root=Files.createTempDirectory("life-")
        try { WindowsDb(root).use{db->
            val api=scripted {raw->
                val x=JSONObject(JSONObject(raw).getJSONArray("messages").getJSONObject(1).getString("content"))
                val a=x.getJSONArray("本批新增")
                val ops=(0 until a.length()).map{a.getJSONObject(it)}.filter{it.getString("text").contains("回聚餐破例")}.map{
                    mapOf("op" to "CREATE","sources" to listOf(it.getLong("source")),"text" to it.getString("text"),"kind" to "经历")}
                JSONObject().put("memories",ops).toString()
            }
            val profile=Profile(name="轨迹$r",budget=3200)
            val e=ChatEngine(db,Synthetic(p=profile),api,vectors=v)
            val b=e.memories
            b.load()
            val expected=linkedMapOf<String,JSONObject>()
            val origin=mutableMapOf<Long,String>()
            var first=1L
            var tokens=0
            val log=dir.resolve("life$r.jsonl")
            val actions=dir.resolve("decisions$r.jsonl")
            fun key(n:Memory)=origin[n.sources.firstOrNull()]
            for(x in path){
                val t=x.getInt("t");val k=x.getString("key");val s=x.getString("text")
                val kind=x.getString("kind")
                val stamp=x.getLong("ms")
                val actual=b.recall(s,"",RecallMode.HYBRID,ChatContext(profile,s).spare,"")
                tokens+=actual.view!!.tokens
                val row=Message(role="user",text=s,time=stamp)
                val ids=db.insert(listOf(row,Message(role="assistant",text="听到了",time=stamp+1500,latencyMs=800)))
                val id=ids.first()
                if(k.isNotEmpty()){
                    origin[id]=k
                    val old=actual.picked.find{key(it)==k}
                    if(k!="偏好" || k !in expected) expected[k]=x
                    if(!x.getBoolean("stage")){
                        val op=if(old==null || k=="偏好")"CREATE" else if(k=="印象"||k=="归属")"UPDATE" else "SUPERSEDE"
                        val item=JSONObject().put("op",op).put("text",s).put("kind",kind)
                        if(op!="CREATE")item.put("id",old!!.id).put("version",old.revision)
                        val raw=JSONObject().put("messages",listOf("听到了")).put("memories",listOf(item)).toString()
                        b.gate.withLock {
                            val d=b.prepare(operations(raw,""),actual.picked,listOf(row.copy(id=id)),false)
                            b.commit(d.rows)
                            actions.appendText(gson.toJson(listOf(t,id,op,actual.picked.map{it.id},d.events))+"\n")
                        }
                    }
                }
                if(t%50!=0)continue
                val archive=b.archive
                val plan=archive.plan(first,ids.last())
                archive.start(plan)!!.join()
                first=ids.last()+1
                val snap=withTimeout(30000){b.items.first{z->z.none(b::needsIndex)}}
                if(t !in listOf(50,100,200,500,1000))continue
                val dbfile=dir.resolve("role$r-$t.db")
                val sql=WindowsDb::class.java.getDeclaredField("db").apply{isAccessible=true}.get(db) as Connection
                sql.createStatement().use{it.execute("vacuum into '"+dbfile.absolutePath.replace("'","''")+"'")}
                val active=snap.filter{it.active}
                val groups=active.groupBy{key(it)}
                val tests=expected.map { (key,g)->
                    val list=groups[key].orEmpty()
                    val good=list.any{it.text.endsWith(g.getString("text"))}
                    val unique=key=="偏好" || list.all{it.text.endsWith(g.getString("text"))}
                    val ask=g.getString("ask")
                    val recall=b.recall("你记得"+ask+"吗","",RecallMode.HYBRID,1500,"")
                    val versions=path.take(t).filter{it.getString("key")==key}
                    val past=if(versions.size>=2 && key!="偏好"){
                        val prev=versions[versions.lastIndex-1].getString("text")
                        b.recall("以前"+ask+"呢","",RecallMode.HYBRID,1500,"").block.contains(prev)
                    }else null
                    mapOf("key" to key,"present" to good,"correct" to (good&&unique),"conflict" to (!unique&&list.size>1),
                        "past" to past,"hit" to recall.picked.any{it in list && it.text.endsWith(g.getString("text"))},
                        "selected" to recall.picked.map{it.id})
                }
                log.appendText(gson.toJson(mapOf("r" to r,"t" to t,"active" to active.size,"inactive" to snap.size-active.size,
                    "revs" to snap.sumOf{it.history.size},"dup" to groups["偏好"].orEmpty().size.minus(1).coerceAtLeast(0),
                    "missing" to active.count{it.sources.isEmpty()},"pending" to active.count{it.proof?.confirmed==false},
                    "bytes" to dbfile.length(),"vector" to snap.sumOf{it.vector?.size?:0},"tokens" to tokens.toDouble()/t,
                    "indexed" to active.count{!b.needsIndex(it)},"tests" to tests,"batches" to b.ledger.value.receipts.size,
                    "covered" to b.ledger.value.receipts.sumOf{it.covered?.size?:((it.last-it.first+1).toInt())}))+"\n")
            }
            engineStop(e)
            println("trajectory "+r)
        }}finally{root.toFile().deleteRecursively()}
    }
}
