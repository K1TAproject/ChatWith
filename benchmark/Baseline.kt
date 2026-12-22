package com.k1taproject.chatwith

import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

val output=File(".local/bench025")
val gson=Gson()
val notes=output.resolve("notes").readLines()
val questions=output.resolve("queries").readLines().map { it.substringAfter('\t') }
internal suspend fun withDb(block:suspend (WindowsDb)->Unit) {
    val root=Files.createTempDirectory("cw-trial-")
    try { WindowsDb(root).use { block(it) } } finally { root.toFile().deleteRecursively() }
}
fun String.write(vararg data:Pair<String,Any?>) {
    output.resolve("$this.jsonl").appendText(gson.toJson(data.toMap())+"\n")
}
suspend fun engineStop(e:ChatEngine) {
    e.memories.stop()
    e.memories.scope.coroutineContext.job.join()
}
suspend fun model(dir:File):LocalVectors {
    val v=LocalVectors(dir){ checkNotNull(Baseline::class.java.getResourceAsStream("/$BUNDLED_MODEL")) }
    check(withTimeout(60000){v.state.first{!it.working}}.ready)
    return v
}

object Baseline {
    @JvmStatic fun main(args:Array<String>) {
        val root=Files.createTempDirectory("cw-vector").toFile()
        try { runBlocking {
            val v=model(root)
            try {
                when(args.single()) {
                    "offline" -> {
                        for(f in listOf("ops","split","sequences","ctx","store")) output.resolve("$f.jsonl").writeText("")
                        split()
                        transactions()
                        stress()
                        contexts(v)
                    }
                    "checks" -> { checks(v); holdout(v) }
                    "paid" -> paid(v)
                    "follow-paid" -> follow(v)
                    else -> error("choose offline or paid")
                }
            } finally { v.close() }
        } } finally { root.deleteRecursively() }
    }
}

private fun split() {
    for(line in output.resolve("bubbles").readLines()) {
        val r=JSONArray(line)
        val text=r.getString(1)
        val gold=r.getJSONArray(2).map { it.toString() }
        var parse="结构化"
        val messages=if(r.getBoolean(4)) parseMessages(text) { parse=it } else listOf(text)
        val got=messages.flatMap(::replyBubbles)
        fun chars(list:List<String>)=list.joinToString("").filter{it.isLetterOrDigit()||it.isSurrogate()}
        "split".write("row" to r.toList(),"actual" to got,"ok" to (got==gold),"mode" to parse,
            "lost" to (chars(gold)!=chars(got)), "empty" to got.any{it.isBlank()},
            "dup" to got.any{word->got.count{it==word}>maxOf(1,gold.count{it==word})})
    }
}

private suspend fun transactions() {
    val words="聚餐 摄影 烘焙 潜水 唱歌 桌游 旅行 滑雪 钓鱼 骑行".split(" ")
    for(type in 0..9) for((i,w) in words.withIndex()) withDb { db ->
        val role=Synthetic()
        val e=ChatEngine(db,role,ChatApi())
        val b=e.memories
        b.load()
        val a="我喜欢$w"
        val z="我不喜欢$w"
        val para="我特别中意$w"
        val impression="他似乎不爱$w"
        val init=if(type==6) impression else a
        val alt=if(type==4) z else para
        val ids=db.insert(listOf(init,alt,"其实是小范围$w",a).map{Message(role="user",text=it)})
        val src=db.recent()
        fun cmd(op:String,id:Int=0,txt:String="",proof:Long=ids[1]) =
            JSONObject().put("op",op).put("text",txt).put("reason","新证据").put("sources",listOf(proof)).apply {
                if(id>0) put("id",id)
                if(op=="MERGE") put("mergeIds",listOf(2))
                if(op=="CREATE" && type==6) put("kind","印象")
            }
        val events=mutableListOf<String>()
        fun plan(vararg tasks:JSONObject,snapshot:List<Memory> = b.items.value,ver:Long=b.manualVersion,
            evidence:List<Message> =src):Changes {
            val raw=JSONObject().put("memories",tasks.toList()).toString()
            events.add(raw)
            val diff=b.prepare(operations(raw,"",true),snapshot,evidence,true,manualSnapshot=ver)
            events+=diff.events
            return diff
        }
        suspend fun apply(vararg actions:JSONObject) { b.commit(plan(*actions).rows) }
        fun list()=b.items.value
        apply(cmd("CREATE",txt=init,proof=ids.first()))
        val before=list()
        val version=b.manualVersion
        val ok=when(type){
            0->{apply(cmd("CREATE",txt=a,proof=ids.last()),cmd("IGNORE"));list()==before}
            1->{apply(cmd("CREATE",txt=para));list().size==1}
            2->{apply(cmd("REINFORCE",1,proof=ids.first()));list()==before}
            3->{apply(cmd("REINFORCE",1,proof=ids.last()));list().single().let{it.importance==4 && it.sources.size==2}}
            4->{apply(cmd("CREATE",txt=z));apply(cmd("MERGE",1,a));list().filter{it.active}.map{it.text}==listOf(a,z)}
            5->{apply(cmd("SUPERSEDE",1,para));list().size==2 && !list()[0].active && list()[1].active &&
                2L in list()[0].history.last().related && 1L in list()[1].history.last().related}
            6->{apply(cmd("UPDATE",1,"可能喜欢小范围$w",ids[2]));val row=list().first()
                row.kind=="印象" && row.history.last().before==init && ids[2] in row.sources && row.revision==2}
            7->{val old=before.first()
                b.save(old.copy(locked=i%3==0,text=if(i%3==1)z else a),delete=i%3==2)
                val current=list()
                val op=if(i%3==2)cmd("CREATE",txt=a,proof=ids.first()) else cmd("INVALIDATE",1)
                b.commit(plan(op,snapshot=if(i%3==0)current else before,ver=if(i%3==0)b.manualVersion else version).rows)
                list()==current}
            8->{
                b.save(Memory(text=para))
                val prior=db.readMemories(1)
                val merged=plan(cmd("MERGE",1,a))
                val invalid=runCatching { plan(cmd("INVALIDATE",1),cmd("CREATE",txt="坏来源",proof=999)) }.isFailure
                val rolled=runCatching {
                    val rows=merged.rows.map{MemoryRow(it.id,gson.toJson(it),null)}
                    // Force SQLite to abort after the first participant was written.
                    val field=WindowsDb::class.java.getDeclaredField("db").apply{isAccessible=true}
                    val conn=field.get(db) as java.sql.Connection
                    conn.createStatement().use { it.execute("CREATE TEMP TRIGGER bomb BEFORE INSERT ON memories WHEN NEW.number=2 BEGIN SELECT RAISE(ABORT,'fixture'); END") }
                    try {db.writeMemories(1,rows)} finally {conn.createStatement().use{it.execute("DROP TRIGGER bomb")}}
                }.exceptionOrNull()
                val unchanged=db.readMemories(1)==prior
                b.commit(merged.rows)
                invalid && rolled?.message?.contains("fixture")==true && unchanged && list().count{it.active}==1 &&
                    list().first().history.last().related.containsKey(2L)}
            else->{
                val other=db.create(Profile(name="甲"))
                val failed=runCatching{plan(cmd("INVALIDATE",1),evidence=src.map{it.copy(chatId=other)})}.isFailure
                val op=cmd("INVALIDATE",1)
                apply(op)
                val once=list()
                b.commit(plan(op,snapshot=before).rows)
                failed && !once.first().active && once==list() && db.readMemories(other).isEmpty()
            }
        }
        "ops".write("type" to type,"i" to i,"ok" to ok,"events" to events,"rows" to list())
        engineStop(e)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun stress() = withDb { db ->
    val second=db.create(Profile(name="乙"))
    val rng=Random(24021)
    runTest(timeout=5.minutes) {
        repeat(1000) { i ->
            val kind=i%14
            val errors=mutableSetOf<String>()
            val calls=mutableListOf<String>()
            val script=mutableListOf<String>()
            val clock=testScheduler
            val latency=rng.nextLong(150,850)
            val e=Simulation(clock,{ request ->
                calls+=request.input
                if(request.body.contains("未发草稿")) errors+="draft"
                val n=calls.size
                // A second transport completion must not be able to resume the same continuation.
                if(kind==12){
                    val token=CompletableDeferred<Unit>()
                    check(token.complete(Unit) && !token.complete(Unit))
                    token.await()
                }
                if(kind==5) withContext(NonCancellable){delay(latency)} else delay(latency)
                if(kind in 8..9) throw ChatError(if(kind==8)"请求超时" else "请求失败")
                ModelReply(listOf("甲$n，乙$n。丙$n"),latency,1,TokenDetail(null,null,null,null,null,null,null),
                    """{"messages":["甲$n，乙$n。丙$n"],"memories":[{"op":"CREATE","text":"已送达$n","bubble":1}]}""")
            },rng,db,Synthetic(),ChatApi())
            e.memories.load()
            val session=object:SimSession(e,this) {
                override var draft=""
                override var busy=false
                override var error:String?=null
            }
            fun tick(ms:Long) { advanceTimeBy(ms); runCurrent() }
            fun edit(x:String) {script+="$currentTime edit $x";session.editDraft(x);runCurrent()}
            fun send(x:String){edit(x);session.send();runCurrent()}
            send("首句")
            val more=rng.nextInt(1,5)
            if(kind==0) repeat(more){tick(rng.nextLong(50,1600));send("追加$it")}
            if(kind in 1..3) {
                tick(rng.nextLong(30,1700))
                repeat(if(kind==1) 6 else 1) {
                    edit("未发草稿$it")
                    if(kind==1) tick(rng.nextLong(1600,4500))
                }
                if(kind==3)edit("")
                if(kind!=1)tick(if(kind==3)1799 else 7999)
                if(calls.isNotEmpty())errors+="early"
                while(calls.isEmpty() && session.busy)tick(50)
            } else tick(1800)
            if(kind==4 || kind==5 || kind==10 || kind==11 || kind==13) {
                tick(rng.nextLong(1,latency))
                when(kind){
                    4->edit("未发草稿")
                    5->send("插话")
                    10->e.clear()
                    11->e.delete()
                    13->db.insert(listOf(Message(role="user",text="乙角色",chatId=second)))
                }
            }
            if(kind==6 || kind==7) {
                tick(latency)
                while(db.recent().none{it.role=="assistant"} && session.busy)tick(5)
                if(e.memories.items.value.isNotEmpty())errors+="earlyMemory"
                edit("未发草稿")
                tick(rng.nextLong(500,7900))
                if(db.recent().count{it.role=="assistant"}!=1)errors+="pause"
                if(kind==7)send("插话") else if(rng.nextBoolean())edit("")
            }
            tick(24000)
            val actual=db.recent().asReversed()
            val expected=when(kind){
                5->listOf("甲2","乙2","丙2")
                7->listOf("甲1","甲2","乙2","丙2")
                in 8..11->emptyList()
                else->listOf("甲1","乙1","丙1")
            }
            val sent=actual.filter{it.role=="assistant"}.map{it.text}
            val users=actual.filter{it.role=="user"}.map{it.text}
            val userGold=when(kind){
                10,11->emptyList()
                0->listOf("首句")+(0 until more).map{"追加$it"}
                5,7->listOf("首句","插话")
                else->listOf("首句")
            }
            val total=if(kind in listOf(5,7))2 else 1
            if(calls.size!=total)errors+="calls"
            if(kind==0 && calls.firstOrNull()!=userGold.joinToString("\n"))errors+="merge"
            if(sent!=expected || users!=userGold)errors+="order"
            if(sent.any{it !in expected})errors+="stale"
            if(sent.distinct().size!=sent.size)errors+="duplicate"
            if(e.memories.items.value.map{it.text}!=(if(expected.isEmpty())emptyList() else listOf("已送达$total")))errors+="memory"
            if(db.recent(Long.MAX_VALUE,second).map{it.text}!=(if(kind==13)listOf("乙角色")else emptyList()) ||
                db.readMemories(second).isNotEmpty() || actual.any{it.chatId!=1})errors+="cross"
            if(kind in 8..9 && session.error==null) errors+="failure"
            "sequences".write("i" to i,"kind" to kind,"calls" to calls,"errors" to errors,"sent" to sent,"script" to script,"latency" to latency)
            e.memories.stop()
            db.clear(1);db.clear(second);db.eraseMemories(1)
        }
    }
}

private suspend fun contexts(v:LocalVectors) {
    // Same 1,000 turns, all three modes. Contiguous blocks of 200, increasing corpus.
    val prev=mutableMapOf<RecallMode,RequestView>()
    val profile=Profile(memory="和我聊天时不用敬语，别叫我全名")
    var history=listOf<Message>()
    for((group,n) in listOf(50,200,500,1000,5000).withIndex()) withDb { db ->
        val e=ChatEngine(db,Synthetic(p=profile),ChatApi(),vectors=v)
        val b=e.memories
        b.load()
        val batch=notes.take(n).mapIndexed{i,t->Memory(id=i+1L,text=t,created=1797000000000).revised("手动新增")}
        b.gate.lock()
        try{b.commit(batch)}finally{b.gate.unlock()}
        suspend fun ready()=withTimeout(180000L){b.items.first{ rows-> rows.none(b::needsIndex) }}
        ready()
        db.insert(history)
        val samples=listOf("今天绕路经过那家新书店，门口排队的人比上周多了不少。","刚把窗边的植物挪进来，天气好像有点反常。","天快黑了，回家路上想顺便吃点热乎的。")
        repeat(200){j->
            val t=group*200+j
            val q=when {
                j==100->questions[0]
                j%10==8->samples.joinToString("").repeat(6)+questions[j%100]
                j%10==9->"诶\n想起来了\n"+questions[j%100]
                else->questions[j%100]
            }
            val role=e.memories.role as Synthetic
            role.p=profile.copy(budget=if(j%100<50)2200 else 10200)
            if(j==100)role.p=role.p.copy(budget=10200)
            for(mode in RecallMode.entries){
                val x=e.preview(q,mode)
                val prior=prev.put(mode,x)
                val shared=prior?.let{commonPrefix(it,x)}?:0
                val prefix=x.parts.take(shared).sumOf{messageTokens(it.substringAfter('\n'))}
                var change:Int?=null
                if(j==100){
                    val after=x.parts.last()
                    change=if(after.contains("小橘"))1 else 0
                }
                "ctx".write("t" to t,"mode" to mode.name,"n" to n,"budget" to x.budget,"tokens" to x.estimate,
                    "persona" to messageTokens(x.persona)-4,"parts" to x.segments,"excluded" to x.available-x.selected,
                    "reason" to x.selection,"prefix" to prefix,"common" to shared,"change" to change)
            }
            if(j==99){
                val old=e.preview(questions[0])
                b.save(b.items.value.first().copy(text="小时候养过一只橘猫叫小橘，后来送到外婆家"))
                ready()
                val after=e.preview(questions[0])
                "ctx".write("mode" to "revision","n" to n,"shared" to commonPrefix(old,after),
                    "total" to old.parts.size,"different" to (old.body!=after.body),"old" to old.recall!!.selected.firstOrNull(),
                    "new" to after.recall!!.selected.firstOrNull())
            }
            val sent=q.split('\n').map{Message(role="user",text=it)}+Message(role="assistant",text=samples[t%3],latencyMs=940,
                detail=TokenDetail(2000,2200,1400,120,512,888,0.001))
            history=history+sent
            db.insert(sent)
        }
        engineStop(e)
    }
    val path=Files.createTempDirectory("cw-size")
    try { WindowsDb(path).use{db->
        val file=path.resolve("chat.db").toFile()
        val start=file.length()
        db.insert(history)
        "store".write("turns" to 1000,"messages" to history.size,"bytes" to file.length()-start)
    } } finally {path.toFile().deleteRecursively()}
}
