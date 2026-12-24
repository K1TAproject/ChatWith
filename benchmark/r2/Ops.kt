package com.k1taproject.chatwith

import org.json.JSONObject
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

suspend fun opsTest(v:LocalVectors) {
    val dest=output.resolve("oplog.jsonl")
    check(dest.createNewFile())
    for(line in output.resolve("cases").readLines()) withDb { db ->
        val c=JSONObject(line)
        val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=v)
        val b=e.memories
        b.load()
        val messages=mutableListOf<Message>()
        val trace=mutableListOf<Any>()
        val steps=c.getJSONArray("steps")
        for(i in 0 until steps.length()){
            val x=steps.getJSONObject(i)
            val text=x.getString("text")
            val snap=b.items.value
            val ver=b.manualVersion
            if(x.has("manual")){
                val n=snap.single()
                when(x.getString("manual")){
                    "删除"->b.save(n,true)
                    "人工编辑"->b.save(n.copy(text="人工更正"))
                    else -> b.save(n.copy(locked=true))
                }
            }
            val a=Message(role=x.getString("role"),text=text)
            val row=if(x.has("reuse"))messages[x.getInt("reuse")-1] else a.copy(id=db.insert(listOf(a)).single())
            messages.add(row)
            val stage=x.optBoolean("stage")
            val actions=x.getJSONArray("acts")
            if(stage)for(j in 0 until actions.length())actions.getJSONObject(j).put("sources",listOf(row.id))
            val raw=JSONObject().put("messages", listOf("嗯")).put("memories",actions).toString()
            val parsed=operations(raw,"",stage)
            val diff=b.gate.withLock{
                b.prepare(parsed,snap,listOf(row),stage,manualSnapshot=ver).also { b.commit(it.rows) }
            }
            trace.add(mapOf("events" to diff.events,"count" to b.items.value.count{it.active},"change" to diff.rows.map{it.id}))
        }
        withTimeout(5000){ b.items.first { it.none(b::needsIndex) } }
        val saved=db.readMemories(1).map{gson.fromJson(it.data,Memory::class.java)}
        "oplog".write("i" to c.getInt("num"),"events" to trace,"rows" to saved)
        engineStop(e)
    }
}
