package com.k1taproject.chatwith

import kotlinx.coroutines.*
import java.io.File

// Reuse the same guarded transport, budget, and official chat/preview methods for every paid case.
internal suspend fun extra(meter:Meter,v:LocalVectors,runJob:suspend (suspend Scenario.()->Unit)->Unit)=coroutineScope {
    val cases=File("benchmark/r2/chains.txt").readLines().filter(String::isNotBlank)
    for((i,line) in cases.withIndex())launch(Dispatchers.IO){
        val a=line.split('|')
        val name=if(i<20)"P$i" else "D"+(i-20)
        runJob {
            repeat(3){chat("$name-$it",a[it])}
            archive("$name-stage")
            engine.clear()
            chat("$name-ask",a[3],RecallMode.HYBRID)
        }
    }
    val prompts=listOf("今天想去逛逛","我又要准备饮水了","今晚准备去实验室","出门带伞吗","周末干点啥","又到果园了","这个节怎么过","最近练得累","想骑车兜风","想出门住两晚")
    for((i,p) in prompts.withIndex())launch(Dispatchers.IO){
        val t=2*i+1
        val note=corpus(20)[t-1]
        for(g in 0..2)runJob {
            val row=note.copy(mentioned=if(g==2)0L else System.currentTimeMillis())
            book.seedRows(listOf(row))
            if(g!=2)db.insert(listOf(Message(role="user",text="你刚说什么"),Message(role="assistant",text=note.text,latencyMs=900)))
            chat("C$i-$g",p,if(g==1)RecallMode.OFF else RecallMode.HYBRID)
        }
    }
}
internal suspend fun scalePaid(meter:Meter,v:LocalVectors){
    for((idx,n) in listOf(1000,5000,10000).withIndex()){
        val data=indexed(n)
        val rows=data.map{MemoryRow(it.id,gson.toJson(it),it.vector)}
        val tasks=qs.filter{it.getString("c")=="联合"}.drop(idx*10).take(10)
        // Each mode starts with a new SQLite database and the identical ordered history.
        for(mode in RecallMode.entries)withDb {db->
            db.writeMemories(1,rows)
            val run=Scenario(db,meter,v)
            try {
                run.ready()
                for((i,x) in tasks.withIndex()){
                    db.clear(1)
                    val j=idx*10+i
                    val start=1730000000000L
                    val lines=listOf(x.getJSONArray("facts").join("，"))+(1..200).map{"路过公园第"+it+"次，今天也没有看到那只黑色的鸟。"}+data[150+j].text
                    db.insert(lines.flatMapIndexed{k,t->listOf(Message(role="user",text=t,time=start+10000*k),Message(role="assistant",text="这事儿我听到了",time=start+10000*k+1000,latencyMs=800))})
                    run.chat("B$j-"+mode.name,x.getString("q"),mode)
                }
            }finally{engineStop(run.engine)}
        }
    }
}
