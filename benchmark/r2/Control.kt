package com.k1taproject.chatwith

import kotlinx.coroutines.sync.withLock

suspend fun control(v:LocalVectors) = withDb { db ->
    check(output.resolve("control.jsonl").createNewFile())
    val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=v)
    val b=e.memories
    b.seedRows(indexed(5000))
    val short=qs.filter{it.getString("h")!=""}
    for((i,x) in short.withIndex()){
        val h=x.getString("h")
        val other=short[(i+7)%25].getString("h")
        for(history in listOf(other+"，还有"+h,h+"，还有"+other)){
            db.insert(listOf(Message(role="user",text=history),Message(role="assistant",text="嗯",latencyMs=800)))
            val r=e.preview(x.getString("q"),RecallMode.HYBRID)
            "control".write("i" to x.getInt("num"),"h" to history,"ids" to r.recall!!.selected.map{it.substringBefore(' ').drop(1).toLong()})
            db.clear(1)
        }
    }
    for(x in qs.take(25)){
        val n=b.items.value[x.getInt("num")-1]
        val q=x.getString("q")
        val orig=b.recall(q,"",RecallMode.HYBRID,1500,"")
        val diff=listOf("行",n.text).flatMap{s->listOf(false,true).map{declared->
            b.prepare(emptyList(),listOf(n),emptyList(),false,Message(role="assistant",text=s),
                used=if(declared)setOf(n.id)else emptySet()).rows.isNotEmpty()
        }}
        b.gate.withLock{b.commit(listOf(n.copy(mentioned=System.currentTimeMillis())))}
        fun lookup(s:String,max:Int=1500)=b.recall(s,"",RecallMode.HYBRID,max,"").picked.any{it.id==n.id}
        "control".write("i" to x.getInt("num"),"check" to diff,"orig" to orig.picked.any{it.id==n.id},
            "cool" to lookup(q),"direct" to lookup("还记得"+q+"吗"))
        b.gate.withLock{b.commit(listOf(n))}
    }
    engineStop(e)
}
