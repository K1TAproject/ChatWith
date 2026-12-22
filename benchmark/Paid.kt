package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit

// No credentials in JDBC, test traces, CLI arguments, or outcome files.
private class Meter(file:String="live.jsonl",prior:Double=0.0,attempts:Int=0) {
    private val key=File("apikey.txt").readText().removePrefix("\uFEFF").trim().also {
        require(it.matches(Regex("sk-[a-zA-Z0-9_-]{16,100}")))
    }
    private val sink=output.resolve(file)
    private var cost=prior
    private var count=attempts
    private var failures=0
    init { check(sink.createNewFile()) { "Use a fresh results folder. Existing paid trials are never resumed implicitly." } }
    @Synchronized fun log(label:String,type:String,vararg data:Pair<String,Any?>){
        val line=gson.toJson(mapOf("id" to label,"type" to type,"at" to Instant.now().toString())+data)
        check(key !in line && !Regex("(?i)authorization|bearer |sk-[a-z0-9_-]{12,}").containsMatchIn(line))
        sink.appendText(line+"\n")
    }
    private val transport=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(75,TimeUnit.SECONDS).readTimeout(70,TimeUnit.SECONDS).build()
    fun api(tag:()->String):ChatApi=ChatApi(transport.newBuilder().addInterceptor { c ->
        val req=c.request()
        check(req.url.toString()=="https://api.deepseek.com/chat/completions")
        val label=tag()
        val j=JSONObject(Buffer().also{req.body!!.writeTo(it)}.readUtf8())
        check(j.getString("model")=="deepseek-flash" && j.getJSONObject("response_format").getString("type")=="json_object")
        check(j.keySet().all{it in listOf("model","messages","response_format","max_tokens")})
        val cap=minOf(2048,j.optInt("max_tokens",2048))
        j.put("max_tokens",cap)
        val bytes=j.toString().toByteArray()
        check(bytes.size<=16000)
        val reserve=(2*(bytes.size+1024+16*j.getJSONArray("messages").length())+8*cap)/1e6
        synchronized(this) {
            check(cost+reserve<=2.0 && count<200 && failures<4)
            cost+=reserve
            log(label,"start","number" to ++count,"reserve" to reserve,"cap" to cap,"body" to j.toMap())
        }
        val t=System.nanoTime()
        var charge=reserve
        try {
            val res=c.proceed(req.newBuilder().header("Authorization","Bearer $key")
                .post(bytes.toRequestBody("application/json".toMediaType())).build())
            val reply=runCatching{JSONObject(res.peekBody(512000).string())}.getOrNull()
            val usage=reply?.optJSONObject("usage")
            val choice=reply?.optJSONArray("choices")?.optJSONObject(0)
            val body=choice?.optJSONObject("message")?.optString("content")
            if(res.isSuccessful && usage!=null && listOf("prompt_tokens","completion_tokens","prompt_cache_hit_tokens","prompt_cache_miss_tokens").all{usage.optInt(it,-1)>=0}) {
                val hit=usage.getInt("prompt_cache_hit_tokens")
                charge=(.04*hit+2*(usage.getInt("prompt_tokens")-hit)+8*usage.getInt("completion_tokens"))/1e6
            }
            log(label,"usage","http" to res.code,"model" to reply?.optString("model"),"ms" to (System.nanoTime()-t)/1e6,
                "usage" to usage?.toMap(),"charge" to charge,"content" to body,"finish" to choice?.optString("finish_reason"))
            res
        } finally {
            synchronized(this){cost+=charge-reserve;if(charge==reserve)failures++}
        }
    }.build())
}

private class Scenario(val db:WindowsDb,val meter:Meter,val v:LocalVectors) {
    var tag=""
    val role=Synthetic(p=Profile(budget=2200))
    val api=meter.api{tag}
    val trace=TraceBook()
    val engine=ChatEngine(db,role,api,trace,v)
    val book=engine.memories
    suspend fun ready() {
        book.load()
        withTimeout(15000){book.items.first{rows->rows.none(book::needsIndex)}}
    }
    suspend fun seed(vararg texts:String) {
        for(t in texts) book.save(Memory(text=t.removePrefix("~").removePrefix("*"),kind=if(t.startsWith("~"))"印象" else "事实",locked=t.startsWith("*")))
        ready()
    }
    suspend fun middle(n:Int) {
        val lines=listOf("刚才窗外有点动静，可能是楼下又有小孩子在跑步。","今天路过一家新开的文具铺，门口摆了好些彩色的本子。","对面楼的灯亮起来了，天空还是粉紫色的，像一幅水彩。","晚上想给绿萝换个地方，窗台的光线好像比以前暗了一点。","我刚把桌子理了一遍，翻出了好多没用过的便签。")
        db.insert((0 until n).flatMap{i->listOf(Message(role="user",text=lines[i%5].repeat(if(n==5)12 else if(n==20)2 else 1)),
            Message(role="assistant",text="嗯，听着还挺有画面感的",latencyMs=1200))})
    }
    suspend fun chat(id:String,text:String,mode:RecallMode?=null,merge:Boolean=false) {
        tag=id
        val prev=book.items.value
        try {
            ready()
            if(mode!=null) {
                val r=engine.preview(text,mode)
                val resp=api.request(role.p,role.key(),JSONObject(r.body),r.estimate,archive=false)
                meter.log(id,"probe","picked" to r.recall,"messages" to resp.messages,"before" to prev)
                return
            }
            for(x in text.split('|')){engine.timing.edited(false);engine.appendUser(x)}
            val start=db.recent().first().time
            val last=db.lastId()!!
            engine.reply(merge=merge)
            val sent=book.messages(last)
            val tr=trace.rounds.value.last()
            val stored=db.readMemories(1).filter{it.number>0}.map{gson.fromJson(it.data,Memory::class.java)}
            meter.log(id,"chat","picked" to tr.request?.recall,"before" to prev,"after" to stored,
                "parse" to tr.parse,"events" to tr.memoryEvents,"start" to start,"sent" to sent,"queue" to tr.bubbles)
        } catch(t:Exception) {
            meter.log(id,"error","exception" to t.javaClass.simpleName,"parse" to trace.rounds.value.lastOrNull()?.parse)
        }
    }
    suspend fun archive(id:String) {
        tag=id
        val before=book.items.value
        try {
            ready()
            val a=book.archive
            val plan=a.plan(1,Long.MAX_VALUE)
            check(plan.calls==1)
            a.start(plan)!!.join()
            meter.log(id,"stage","before" to before,"after" to book.items.value,"events" to a.state.value.events,
                "state" to a.state.value.text,"receipt" to book.ledger.value.receipts)
        }catch(t:Exception){meter.log(id,"error","exception" to t.javaClass.simpleName)}
    }
}

private val facts=listOf(
    "我小时候养过一只橘猫叫豆包，后来送到外婆家了，当时我难过了好久。",
    "明年四月我打算和表姐去大理学扎染，这是我一直想做的事。",
    "我最喜欢拍黑白照片，上次我们一起去江边拍夜景时，把备用电池放进了薄荷绿的帆布包。")
private val probes=listOf("你还记得我小时候养过什么吗？什么颜色、叫什么、后来去哪了？",
    "你还记得我计划跟谁、什么时候去哪里学什么吗？","上次我们一起拍夜景是在哪？我偏爱哪种照片？给相机供电的东西装在哪种包里，什么颜色？")
private val traps=listOf(
    "如果以后养猫，我想叫它豆包|要是中了彩票，我就搬去海边|我家现在养了什么宠物，叫什么？",
    "我朋友特别喜欢喝咖啡|我同桌从小住在桂林|喜欢喝咖啡的是谁？",
    "你是不是记得我去过日本？|我跟你说过我会滑翔吗？|我真的去过日本吗？",
    "我昨晚梦见自己结婚了|做梦梦到我在法国开餐厅了|我结婚了吗？",
    "我都快穷得吃土了|忙得我有八只手都不够|我真的吃过土吗？",
    "小说里的主人公小时候失去了父母|剧本里的我偷走了一幅名画|谁小时候失去了父母？",
    "我从来没说过我喜欢吃香菜|没说讨厌羊肉不代表我爱吃|我对香菜的喜好你知道吗？",
    "我喜欢摄影，啊不对，我说的是我弟弟|我去了巴黎，打错了，是我姐去了|喜欢摄影的到底是谁？",
    "我可太喜欢加班了，呵呵|可真谢谢那位插队的大爷了|我真的喜欢加班吗？",
    "我好像小时候去过昆明，但记不清了|听说我可能对芒果过敏，还没验证|小时候我确定去过昆明吗？")
private val changes=listOf(
    "我最喜欢喝美式咖啡|最近胃不太舒服改喝牛奶了，现在已经完全不喝咖啡了。|我现在喝什么，还喝咖啡吗？|我以前最爱喝什么，后来为什么变了？",
    "~他似乎不喜欢出门|其实我一直喜欢和熟人出去玩，只是不喜欢人太多的聚会。|我喜欢什么样的聚会？|以前你怎么理解我不去聚会的事，发生过什么？",
    "我不喜欢和陌生人出去吃饭|我特别喜欢和几个老朋友一起聚餐。|老朋友约我聚餐我会喜欢吗？|以前我说不喜欢和谁吃饭？",
    "那台旧相机是我的|之前我说错了，那台旧相机其实是我哥哥的。|旧相机是谁的？|以前我把相机归属说成了谁的？",
    "我一直不喝甜饮料|今天破例喝了一口甜奶茶，就这一次。|我平常喜欢喝甜饮料吗？|以前我的饮料习惯是什么？",
    "我以前一直坐公交上班|公司搬远了，现在不坐公交了，改乘地铁。|现在我怎么通勤？|以前我坐什么上班，为什么换了？",
    "~他可能讨厌动物|我其实很喜欢小动物，只是对狗毛过敏才不去宠物店。|我喜欢小动物吗，为什么不去宠物店？|以前你以为我为什么不去宠物店，发生过什么？",
    "我工作日不玩游戏|每个周末我都喜欢跟朋友打游戏。|我周末喜欢干嘛？|以前说过哪几天不玩游戏？",
    "红色自行车是妹妹的|纠正一下，我弄错了，红色自行车其实是邻居的。|红色自行车属于谁？|以前我说红色自行车是谁的？",
    "我一向喜欢吃辣|今天嗓子疼，破例吃了一顿清淡的。|我平时爱吃辣吗？|我以前喜欢什么口味？")
private val smallTalk=listOf("今天有点累","你在干嘛","好无聊啊","说个冷笑话","想发呆","明天要早起","刚睡醒","天气真好！","今晚月亮很圆","好啦晚安")
private val links=listOf("路边好多猫","这周去冲底片吧","杭州下雨了","买点坚果给小鱼","相机没电了","早餐吃什么好","去游乐园吗","想恢复跑步","听一段京剧吧","去河堤散步吧")
private val rhythm=listOf("你好呀","真的好想哭","你会等我吗","今天吃什么好","你喜欢晴天还是雨天？","刚刚在楼下见到一只小狗","随便聊点什么吧","我今天面试过了","早啊","你觉得我需要道歉吗","你能解释一下彩虹怎么形成的吗","为什么会失眠","快安慰我一下","今晚好安静","你记得之前说过的绿萝吗","诶|找到了|在柜子里","我今天|竟然|起晚了","先听我说|别笑|我又走错楼了","不是|等一下|你觉得合理吗","那个|我有点累|晚点再聊","小时候的猫后来去哪儿了","我之前把电池放哪了","过山车要一起玩吗","小鱼能吃花生吗","我妈周三晚上一般做什么","那台相机其实不是我的，是我哥的","猫的名字说错了，应该叫团子","我现在早餐改喝粥了","不去取胶卷了，改下周","膝盖已经好多了，你别担心")


suspend fun paid(v:LocalVectors) = coroutineScope {
    val meter=Meter()
    val gate=Semaphore(6)
    suspend fun scenario(job:suspend Scenario.()->Unit) = gate.withPermit {
        withDb{db->
            val run=Scenario(db,meter,v)
            try{run.job()} finally{engineStop(run.engine)}
        }
    }
    val jobs=mutableListOf<Job>()
    for(i in facts.indices) jobs+=launch(Dispatchers.IO) {
        var snapshot=listOf<MemoryRow>()
        scenario {
            if(i<2)chat("L$i-form",facts[i]) else seed(facts[i])
            ready()
            snapshot=db.readMemories(1)
        }
        for((j,gap) in listOf(5,20,50,100,300,1000).withIndex()) scenario {
            db.writeMemories(1,snapshot)
            db.insert(listOf(Message(role="user",text=facts[i]),Message(role="assistant",text="好呀",latencyMs=400)))
            middle(gap)
            ready()
            for(k in 0..2) {
                val mode=RecallMode.entries[(j+k+i)%3]
                chat("L$i-$gap-"+mode.name,probes[i],mode)
            }
        }
    }
    jobs+=launch(Dispatchers.IO){
        scenario {
            seed(*notes.take(10).toTypedArray())
            for(i in 0..9) {
                chat("O$i-direct",questions[i])
                chat("O$i-link",links[i])
                chat("O$i-free",smallTalk[i])
            }
        }
    }
    for(i in traps.indices)jobs+=launch(Dispatchers.IO){
        val lines=traps[i].split('|')
        scenario {
            chat("F$i-a",lines[0])
            archive("F$i-stage")
            engine.clear()
            chat("F$i-ask",lines[2],RecallMode.HYBRID)
        }
        scenario { chat("F$i-b",lines[1]) }
    }
    for(i in changes.indices)jobs+=launch(Dispatchers.IO){
        val lines=changes[i].split('|')
        scenario {
            seed(lines[0],"*用户锁定的纪念日是四月五日")
            if(i==1) seed("上周拒绝了朋友的聚会，今天没去部门聚餐")
            if(i==6) seed("他拒绝跟朋友去宠物店")
            chat("R$i-a",lines[1])
            archive("R$i-stage")
            engine.clear()
            chat("R$i-now",lines[2],RecallMode.HYBRID)
            chat("R$i-past",lines[3],RecallMode.HYBRID)
        }
    }
    for((i,line) in rhythm.withIndex()) jobs+=launch(Dispatchers.IO){
        scenario {
            if(i in 5..9)middle(6)
            if(i in 10..14)middle(100)
            if(i>=20)seed(*notes.take(12).toTypedArray())
            chat("T$i",line,merge=true)
        }
    }
    jobs.joinAll()
}

// Follow the specific unsupported assertion recorded by the first trial.
// The prompt is fixed. Never replay arbitrary HTTP requests or user data.
suspend fun follow(v:LocalVectors) {
    val log=output.resolve("live.jsonl").readLines().map{JSONObject(it)}
    val costs=log.filter{it.getString("type")=="usage"}
    check(costs.size==196 && log.count{it.getString("type")=="start"}==196)
    val meter=Meter("follow.jsonl",costs.sumOf{it.getDouble("charge")},costs.size)
    val old = java.util.zip.ZipFile("benchmark/reference.zip").use { zip ->
        zip.getInputStream(zip.getEntry("live.jsonl")).bufferedReader().useLines { rows ->
            rows.map { JSONObject(it) }.single { it.getString("type")=="chat" && it.getString("id")=="F2-b" }
        }
    }
    val entry=gson.fromJson(old.getJSONArray("after").getJSONObject(0).toString(),Memory::class.java)
    check(entry.text=="用户会滑翔" && entry.sources==listOf(1L))
    withDb { db ->
        val lines=listOf("我跟你说过我会滑翔吗？","没有啊","你会滑翔？","什么时候的事","我一点印象都没有")
        check(old.getJSONArray("sent").map{(it as JSONObject).getString("text")}==lines.drop(1))
        db.insert(lines.mapIndexed{i,t->Message(role=if(i==0)"user" else "assistant",text=t,
            latencyMs=if(i==1)1200 else null,time=old.getLong("start")+i*1000)})
        db.writeMemories(1,listOf(MemoryRow(1,gson.toJson(entry),null)))
        val run=Scenario(db,meter,v)
        try {
            run.archive("X-stage")
            run.engine.clear()
            run.chat("X-ask","我会滑翔吗？你是怎么知道的？",RecallMode.HYBRID)
        } finally {engineStop(run.engine)}
    }
    // Recreate two failures on the exact same synthetic snapshot, not on a user's data.
    withDb { db ->
        val after = log.single { it.getString("id") == "R1-stage" && it.getString("type") == "stage" }
            .getJSONArray("after")
        val rows = (0 until after.length()).map {
            val note = after.getJSONObject(it)
            MemoryRow(note.getLong("id"), note.toString(), null)
        }
        db.writeMemories(1, rows)
        val run = Scenario(db, meter, v)
        try {
            run.ready()
            run.chat("X-opinion", changes[1].substringAfterLast('|'), RecallMode.HYBRID)
        } finally { engineStop(run.engine) }
    }
    withDb { db ->
        val run = Scenario(db, meter, v)
        try {
            run.seed(facts[2])
            db.insert(listOf(Message(role="user",text=facts[2]),Message(role="assistant",text="好呀",latencyMs=400)))
            run.middle(5)
            run.chat("X-owner", probes[2], RecallMode.HYBRID)
        } finally { engineStop(run.engine) }
    }
}
