package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.flow.first
import kotlin.random.Random

// Additional controls, scored separately from the immutable 1,000-sequence run.
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun checks(v:LocalVectors) {
    output.resolve("checks.jsonl").writeText("")
    evidenceChecks()
    // Save the next revision immediately upon observing an indexed row. The collector
    // may not yet have observed the transient state with no outstanding work.
    withDb { db ->
        val e = ChatEngine(db, Synthetic(), ChatApi(), vectors = v)
        val book = e.memories
        book.save(Memory(text = "第一版索引"))
        repeat(60) { i ->
            val row = withTimeout(5000) { book.items.first { it.single().vector != null } }.single()
            val text = if (i % 2 == 0) "海边捡贝壳" else "山里看日出"
            book.save(row.copy(text = text))
            val latest = withTimeout(5000) { book.items.first { it.single().vector != null } }.single()
            check(latest.text == text && latest.revision > row.revision)
            check(!latest.vector!!.contentEquals(row.vector))
        }
        "checks".write("kind" to "rapidEdit", "ok" to true, "revisions" to 60)
        engineStop(e)
    }
    withDb { db ->
        val other=db.create(Profile(name="乙"))
        val random=Random(24022)
        runTest {
            repeat(40) { trial ->
                val calls=mutableListOf<String>()
                var rejected=0
                fun session(id:Int,name:String):Pair<Simulation,SimSession> {
                    val e=Simulation(testScheduler,{ req ->
                        calls+=req.input
                        val answer=CompletableDeferred<ModelReply>()
                        val lag=random.nextLong(100,1300)
                        launch {
                            delay(lag)
                            val text="收到$name"
                            val reply=ModelReply(listOf(text),lag,1,TokenDetail(null,null,null,null,null,null,null),
                                """{"messages":["$text"],"memories":[{"op":"CREATE","text":"只属于$name","bubble":1}]}""")
                            answer.complete(reply)
                            delay(random.nextLong(1,800))
                            if(!answer.complete(reply.copy(messages=listOf("重复$name"))))rejected++
                        }
                        answer.await()
                    },random,db,Synthetic(id),ChatApi())
                    return e to object:SimSession(e,this) {
                        override var draft=""
                        override var busy=false
                        override var error:String?=null
                    }
                }
                val (a,x)=session(1,"甲")
                val (b,y)=session(other,"乙")
                a.memories.load(); b.memories.load()
                x.editDraft("给甲"); x.send();runCurrent()
                advanceTimeBy(random.nextLong(1810,2200))
                y.editDraft("给乙"); y.send();runCurrent()
                x.editDraft("未发草稿");runCurrent()
                advanceUntilIdle()
                fun valid(e:Simulation,name:String)=e.memories.items.value.map{it.text}==listOf("只属于$name")
                val ok=calls==listOf("给甲","给乙") && rejected==2 && valid(a,"甲") && valid(b,"乙") &&
                    db.recent(chatId=1).map{it.text}==listOf("收到甲","给甲") &&
                    db.recent(chatId=other).map{it.text}==listOf("收到乙","给乙")
                "checks".write("kind" to "twoSessions","i" to trial,"ok" to ok,"attemptsRejected" to rejected)
                a.memories.stop();b.memories.stop()
                for(id in listOf(1,other)){db.clear(id);db.eraseMemories(id)}
            }
        }
    }
    // Exercise real state transitions with explicit old and new facts.
    val transitions=listOf("喝美式/喝豆浆","乘公交/骑自行车","住在杭州/住在苏州","学架子鼓/学小提琴","用胶片机/用数码机",
        "上白班/上夜班","在南街取件/在东街取件","留长发/剪短发","周五休息/周三休息","跑半马/练游泳")
    for((i,t) in transitions.withIndex()) withDb { db ->
        val (old,new)=t.split("/")
        val e=ChatEngine(db,Synthetic(),ChatApi())
        val b=e.memories
        b.load()
        val id=db.insert(listOf(Message(role="user",text="以前$old"),Message(role="user",text="现在改为$new")))
        b.save(Memory(text=old,sources=listOf(id.first())))
        val ops=operations("""{"memories":[{"op":"SUPERSEDE","id":1,"version":1,"text":"$new","reason":"明确改为新状态","sources":[2]}]}""","",true)
        val diff=b.prepare(ops,b.items.value,db.recent(),true)
        b.commit(diff.rows)
        val rows=b.items.value
        val ok=rows.size==2 && rows[0].text==old && !rows[0].active && rows[1].text==new && rows[1].active &&
            2L in rows[0].history.last().related && 1L in rows[1].history.last().related &&
            rows[1].sources==listOf(id.last())
        "checks".write("kind" to "state","i" to i,"ok" to ok,"events" to diff.events)
        engineStop(e)
    }
    withDb { db ->
        val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=v)
        val b=e.memories
        b.load()
        // A real user can disable a row before any vectors have been built.
        b.save(Memory(text="小猫豆包的毛色是橘色",active=false))
        b.save(Memory(text="猫咪住在外婆家"))
        withTimeout(10000){while(b.items.value.last().vector==null)delay(10)}
        val err=runCatching{e.preview("猫咪")}.exceptionOrNull()
        val fallback=e.preview("猫咪",RecallMode.WORDS).recall!!.selected
        "checks".write("kind" to "inactive","error" to err?.javaClass?.simpleName,"fallback" to fallback)
        engineStop(e)
    }
}

private suspend fun evidenceChecks() = withDb { db ->
    val e = ChatEngine(db, Synthetic(), ChatApi())
    val b = e.memories
    b.load()
    suspend fun propose(source: String, json: String): Changes {
        val row = Message(role = "user", text = source)
        val id = db.insert(listOf(row)).single()
        val ops = operations("""{"messages":["嗯"],"memories":[$json]}""", "")
        val changes = b.prepare(ops, b.items.value, listOf(row.copy(id = id)), false)
        b.commit(changes.rows)
        return changes
    }
    val claim = """{"text":"用户会滑翔","evidenceType":"明确陈述","evidence":[{"message":1,"quote":"我会滑翔"}]}"""
    val first = propose("我跟你说过我会滑翔吗？", claim).rows.single()
    check(first.proof?.confirmed == false && "未确认" in first.text)
    check(propose("我不想回答", claim).rows.isEmpty())
    check(propose("我会滑翔，玩了三年", """{"op":"UPDATE","id":1,"text":"用户会滑翔，已有三年经验"}""")
        .rows.single().proof?.confirmed == true)
    check(propose("我会滑翔吗？", """{"op":"REINFORCE","id":1}""").rows.isEmpty())
    check(propose("我朋友喜欢摄影", """{"text":"用户喜欢摄影"}""").rows.isEmpty())
    check(propose("我喜欢摄影和绘画", """{"text":"我喜欢摄影"},{"text":"我喜欢绘画"}""").rows.size == 2)
    val opinion = propose("我没去聚餐", """{"kind":"印象","text":"他可能不愿出门聚餐"}""").rows.single()
    val revised = propose("其实跟熟人聚餐我很高兴", """
        {"op":"INVALIDATE","id":${opinion.id}},
        {"text":"他可能喜欢和熟人聚餐","kind":"印象","relatedIds":[${opinion.id}]}""")
    check(revised.rows.size == 2)
    check("不愿出门" !in b.recall("熟人聚餐", "", RecallMode.WORDS, 1500, "").block)
    check("不愿出门" in b.recall("以前熟人聚餐", "", RecallMode.WORDS, 1500, "").block)
    val used = listOf(first.copy(revision = 2, text = "用户会滑翔，已有三年经验"))
    val sent = Message(role = "assistant", text = "你会")
    check(b.prepare(emptyList(), used, emptyList(), false, sent, used = setOf(1L)).rows.isEmpty())
    check(b.prepare(emptyList(), used, emptyList(), false, sent, sentText = "你会滑翔", used = setOf(1L))
        .rows.single().mentioned > 0)
    engineStop(e)
    "checks".write("kind" to "evidence", "ok" to true)
}
