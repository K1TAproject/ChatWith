package com.k1taproject.chatwith

import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first

// A read-only intervention on a bounded candidate list, never installed in the product.
suspend fun compareSelection(v:LocalVectors, offline:Boolean=false) {
    if (!offline) check(!output.resolve("live.jsonl").exists())
    else check(output.resolve("local.jsonl").createNewFile())
    val meter=if(offline) null else Meter("selection-live.jsonl")
    for((i,line) in File("benchmark/v027/selection.jsonl").readLines().withIndex()) withDb { db ->
        val x=JSONObject(line)
        val role=Synthetic(p=Profile(budget=2200))
        val engine=ChatEngine(db,role,ChatApi(),vectors=v)
        val id="S$i"
        try {
            engine.memories.load()
            val notes=x.getJSONArray("notes")
            for(j in 0 until notes.length())engine.memories.save(Memory(text=notes.getString(j),kind="事实"))
            engine.memories.load()
            withTimeout(15000){engine.memories.items.first{rows->rows.none(engine.memories::needsIndex)}}
            x.optJSONArray("history")?.let{h->db.insert(listOf(Message(role="user",text=h.getString(0)),
                Message(role="assistant",text=h.getString(1),latencyMs=100)))}
            val start=System.nanoTime()
            val local=engine.preview(x.getString("question")).recall!!
            val ms=(System.nanoTime()-start)/1e6
            fun ids(rows:List<String>)=rows.map{it.substringBefore(' ').drop(1).toInt()}
            val candidates=(ids(local.selected)+ids(local.excluded)).distinct().take(6)
            if(meter==null){
                "local".write("id" to id,"ids" to ids(local.selected),"ms" to ms,"candidates" to candidates)
                return@withDb
            }
            meter.log(id,"local","ids" to ids(local.selected),"ms" to ms,"candidates" to candidates)
            if(candidates.isEmpty())return@withDb
            val prompt=JSONObject().put("当前",x.getString("question")).put("上文",x.optJSONArray("history"))
                .put("候选",candidates.map{mapOf("id" to it,"text" to notes.getString(it-1))})
            val payload=role.p.payload(org.json.JSONArray().put(JSONObject().put("role","system")
                .put("content","选择直接回答当前问题必需的互补证据，不混用人物和条件，排除重复和不相关项，闲聊可不选。只返回 JSON 如 {\"ids\":[2,1]}。"))
                .put(JSONObject().put("role","user").put("content",prompt.toString()))).put("max_tokens",1024)
            try {meter.api{id}.request(role.p,role.key(),payload,0,archive=true)}
            catch(e:Exception){meter.log(id,"error","exception" to e.javaClass.simpleName)}
        }finally{engineStop(engine)}
    }
}
