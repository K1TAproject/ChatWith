package com.k1taproject.chatwith

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private val source=File("benchmark/v1/datasets")
private val controls=JSONObject(source.resolve("controls.json").readText())
private fun JSONArray.words()=List(length()){getString(it)}
private fun JSONArray.ids()=List(length()){getLong(it)}
private val dbRoot=output
private fun log(o:Map<String,Any?>){ dbRoot.resolve("trial.jsonl").appendText(gson.toJson(o)+"\n") }
private fun msg(t:String,role:String="user")=Message(role=role,text=t,latencyMs=if(role=="assistant")800 else null)
private suspend fun querySet(cases:List<JSONObject>,v:LocalVectors,pots:Boolean=false)=withDb {db->
    val p=Profile(budget=2200)
    val engine=ChatEngine(db,Synthetic(p=p),ChatApi(),vectors=v)
    val b=engine.memories
    val notes=mutableListOf<Memory>()
    val keys=mutableMapOf<String,List<Long>>()
    for(x in cases){
        val id=x.getString("id")
        if(pots && notes.isNotEmpty())continue
        keys[id]=x.getJSONArray("database").words().mapIndexed { j,t->
            val n=if(pots)listOf(49,50,175)[j].toLong()else notes.size+1L
            val old=x.optString("previous")
            val m=Memory(id=n,text=old.ifBlank{t},created=1730000000000).revised("手动新增")
            notes.add(if(old=="")m else m.copy(text=t).revised("更正",m,"UPDATE"));n
        }
    }
    b.load()
    b.gate.withLock{b.commit(notes)}
    withTimeout(180000){b.items.first{it.size==notes.size && it.none(b::needsIndex)}}
    check(db.readMemories(1).size==notes.size)
    for(x in cases){
        val id=x.getString("id")
        val ids=if(pots)keys.values.first()else keys.getValue(id)
        val q=x.getString("new");val h=x.getJSONArray("recent").words()
        if(h.isNotEmpty())db.insert(h.mapIndexed{j,s->msg(s,if(j%2==0)"user" else "assistant")})
        val modes=if(pots)listOf("OFF","K","H","FULL","PART","TRAP")else listOf("OFF","K","H")
        for(m in modes){
            val mode=when(m){"H"->RecallMode.HYBRID;"K"->RecallMode.WORDS;else->RecallMode.OFF}
            val request=engine.preview(q,mode)
            val messages=JSONObject(request.body).getJSONArray("messages")
            val last=messages.getJSONObject(messages.length()-1)
            val prompt=last.getString("content")
            var sent=request.recall!!.selected.map{it.substringBefore(' ').drop(1).toLong()}
            val result=mutableMapOf<String,Any?>("id" to id,"mode" to m,"pool" to notes.size,"map" to ids,"tokens" to request.recall!!.tokens)
            if(m in listOf("H","K")){
                val observer=Observer(m)
                val got=with(observer){b.recall(q,h.takeLast(3).joinToString(" "),mode,ChatContext(p,q).spare,"")}
                check(got.picked.map{it.id}==sent && prompt.startsWith(got.block) && got.view!!.tokens==request.recall!!.tokens){id}
                result.putAll(observer.trace)
                result["drop"]=observer.drops
                result["score"]=observer.factors
            }else if(m!="OFF"){
                sent=when(m){"FULL"->listOf(49L,50L);"PART"->listOf(49L);else->listOf(175L)}
                val schema=engine.preview("电压力锅借给大姨",RecallMode.WORDS).body
                val memory=JSONObject(schema).getJSONArray("messages").let{it.getJSONObject(it.length()-1).getString("content")}
                check(memory.startsWith("【本地记忆"))
                val block=sent.joinToString("\n"){i->JSONObject(memory.lines()[1]).put("id",i).put("内容",notes.first{it.id==i}.text).toString()}
                last.put("content",memory.lines()[0]+"\n"+block+"\n"+prompt)
                result["tokens"]=null
            }
            result["ids"]=sent
            result["injected"]=sent.filter{i->last.getString("content").lineSequence().any{s->
                s.startsWith("{") && runCatching{JSONObject(s).getLong("id")==i}.getOrDefault(false)}}
            result["requested"]=messages.toList()
            log(result)
        }
        if(h.isNotEmpty())db.clear(1)
    }
    engineStop(engine)
}

private suspend fun mutation(x:JSONObject)=withDb {db->
    val e=ChatEngine(db,Synthetic(),ChatApi())
    val b=e.memories;b.load()
    val kind=x.getString("operation")
    val h=x.getJSONArray("history").words()
    val events=mutableListOf<Any>()
    suspend fun applyOne(t:String,proposal:JSONObject,sameSource:Boolean=false){
        val m=msg(t)
        val row=m.copy(id=if(sameSource)1L else db.insert(listOf(m)).single())
        val raw=JSONObject().put("messages",JSONArray().put("嗯")).put("memories",JSONArray().put(proposal))
        val change=b.gate.withLock{
            b.prepare(operations(raw.toString(),"",false),b.items.value,listOf(row),false).also{b.commit(it.rows)}
        }
        events.add(mapOf("source" to row.id,"text" to t,"proposal" to proposal.toMap(),"events" to change.events,
            "active" to b.items.value.filter{it.active}.map{it.text}))
    }
    fun create(t:String)=JSONObject().put("op","CREATE").put("text",t)
    if(kind=="replay"){
        applyOne(h.single(),x.getJSONObject("proposal"))
    }else if(kind=="revise"){
        applyOne(h[0],create(h[0]).put("kind","经历"))
        applyOne(h[0],create(x.getString("impression")).put("kind","印象"),true)
        applyOne(h[1],JSONObject().put("op","UPDATE").put("id",2).put("version",1).put("text",h[1]).put("reason","新说明修正旧印象"))
    }else if(kind=="bad_create"){
        for(t in h)applyOne(t,create(x.getString("claim")))
    }else if(kind=="tattoo"){
        b.save(Memory(text=controls.getJSONObject("tattoo").getString("prior")))
        if(x.getString("claim")!="")applyOne(h.last(),create(x.getString("claim")))
    }else{
        for(t in h)applyOne(t,create(t))
    }
    val states=db.readMemories(1).filter{it.number>0}.map{gson.fromJson(it.data,Memory::class.java)}
    check(states.map{it.id}==b.items.value.map{it.id})
    log(mapOf("id" to x.getString("id"),"mode" to "OPS","trace" to events,"rows" to states))
    engineStop(e)
}
object Bench{
 @JvmStatic fun main(args:Array<String>)=runBlocking{
    val dir=Files.createTempDirectory("cw-bench1-").toFile()
    val v=model(dir)
    try{
        check(output.resolve("trial.jsonl").createNewFile())
        for(split in args){
            if(split=="replay"){
                mutation(JSONObject(output.resolve("replay.json").readText()))
            }else if(split=="pairs"){
                val p=controls.getJSONObject("pot")
                val a=p.getJSONArray("variants")
                querySet(List(a.length()){i->
                    val variant=a.getJSONArray(i)
                    val h=p.getJSONObject("recent").getJSONArray(variant.getString(0)).ids()
                    val t=h.joinToString("，"){p.getJSONArray("facts").getString(p.getJSONArray("ids").ids().indexOf(it))}
                    JSONObject().put("id","pot-$i").put("database",p.getJSONArray("facts")).put("new",variant.getString(1))
                        .put("recent",if(t=="")JSONArray()else JSONArray().put(t).put("这事儿我听到了"))
                },v,true)
                val tattoo=controls.getJSONObject("tattoo")
                val rows=tattoo.getJSONArray("cases")
                for(i in 0 until rows.length()){
                    val row=rows.getJSONArray(i)
                    mutation(JSONObject().put("id","tattoo-$i").put("operation","tattoo").put("claim",row.getString(2))
                      .put("history",JSONArray().put(tattoo.getString("query")).put(row.getString(3).ifBlank{tattoo.getString("query")})))
                }
                mutation(JSONObject().put("id","photo").put("operation","photo").put("history",controls.getJSONArray("photo")))
            }else{
                val data=source.resolve("$split/cases.jsonl").readLines().map{JSONObject(it)}
                querySet(data.filter{it.getString("operation")==""},v)
                data.filter{it.getString("operation")!=""}.forEach{mutation(it)}
            }
            println("completed "+split)
        }
    }finally{v.close();dir.deleteRecursively()}
    Unit
 }
}
