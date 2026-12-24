package com.k1taproject.chatwith
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

val sizes=listOf(200,500,1000,2000,5000,10000)
val qs by lazy { output.resolve("gold").readLines().map{JSONObject(it)} }
fun corpus(n:Int):List<Memory> = output.resolve("corpus").readLines().take(n).map { s ->
    val x=JSONObject(s)
    val prev=x.getString("prev")
    val owner=x.getString("who")
    val m=Memory(id=x.getLong("id"),text=x.getString("text"),created=1730000000000,
        proof=owner.takeIf{it.isNotEmpty()}?.let{Proof(it,"明确陈述",true)})
    if(prev.isEmpty()) m.revised("手动新增") else {
        val old=m.copy(text=prev).revised("旧状态")
        old.copy(text=m.text).revised("变化",old,"UPDATE")
    }
}
suspend fun MemoryBook.seedRows(a:List<Memory>){
    load()
    gate.withLock {commit(a)}
    withTimeout(480000){items.first{list->list.size>=a.size&&list.none(::needsIndex)}}
}
fun MemoryBook.storeIndex(a:List<Memory>){
    output.resolve("vectors").outputStream().buffered().use { stream -> a.forEach{stream.write(it.vector!!)} }
}
fun indexed(n:Int):List<Memory>{
    val raw=output.resolve("vectors").readBytes()
    return corpus(n).mapIndexed{i,m->m.copy(vector=raw.copyOfRange(i*2048,(i+1)*2048),model=output.resolve("version").readText())}
}
suspend fun blind(v:LocalVectors){
    val file=output.resolve("scan.jsonl")
    check(file.createNewFile())
    val vault=ZipFile("benchmark/reference025.zip")
    val old=vault.getInputStream(vault.getEntry("notes")).bufferedReader().readLines()
    val oldQ=vault.getInputStream(vault.getEntry("queries")).bufferedReader().readLines()
    vault.close()
    val cache=mutableListOf<Memory>()
    for(n in sizes+listOf(-5000)) withDb{db->
        val p=Profile()
        val e=ChatEngine(db,Synthetic(p=p),ChatApi(),vectors=v)
        val b=e.memories
        val rows=if(n>0)cache+corpus(n).drop(cache.size) else old.mapIndexed{i,s->Memory(id=i+1L,text=s,created=1797000000000).revised("手动新增")}
        b.seedRows(rows+Memory(id=rows.size+1L,text="已废止的示波器原定周日",active=false))
        if(n>0){
            cache.clear();cache.addAll(b.items.value.take(n))
            if(n==10000){b.storeIndex(cache);output.resolve("version").writeText(v.version)}
        }
        suspend fun test(i:Int,text:String,group:String,h:List<String> = emptyList()){
            if(h.isNotEmpty())db.insert(h.mapIndexed{j,s->Message(role=if(j==h.lastIndex || j==1)"assistant" else "user",text=s,latencyMs=800)})
            val past=h.takeLast(3).joinToString(" ")
            val budget=ChatContext(p,text).spare
            val record=linkedMapOf<String,Any>("n" to n,"i" to i,"q" to text,"history" to h,"group" to group)
            val variant=if(group=="main") listOf("K","H","V","R","Raw","Loose","Wide","Warm") else listOf("H","K")
            for(mode in variant){
                val a=Observer(mode)
                val m=if(mode=="K")RecallMode.WORDS else RecallMode.HYBRID
                val start=System.nanoTime()
                val r=with(a){b.recall(text,past,m,budget,"")}
                val t=(System.nanoTime()-start)/1e6
                val got=r.picked.map{it.id}
                val data=linkedMapOf<String,Any>("ids" to got,"ms" to t,"tokens" to r.view!!.tokens)
                if(mode in listOf("H","K")){
                    val official=e.preview(text,m)
                    val sent=official.recall!!.selected.map{it.substringBefore(' ').drop(1).toLong()}
                    val content=JSONObject(official.body).getJSONArray("messages").let{it.getJSONObject(it.length()-1).getString("content")}
                    data["same"]=sent==got && content.startsWith(r.block) && official.recall!!.tokens==r.view!!.tokens
                    data["ids"]=sent
                    data.putAll(a.trace);data["drop"]=a.drops;data["scores"]=a.factors
                }
                record[mode]=data
            }
            file.appendText(gson.toJson(record)+"\n")
            if(h.isNotEmpty())db.clear(1)
        }
        if(n<0){
            for(i in listOf(16,22,26,30,63,20,29,49))test(i,oldQ[i-1].substringAfter('\t'),"old")
        }else for(x in qs){
            val i=x.getInt("num");val q=x.getString("q");val h=x.getString("h")
            test(i,q,"main",if(h=="")emptyList() else listOf(h,"嗯，你接着说"))
            if(h!=""){
                val other=qs.filter{it.getString("h")!=""}.let{it[(it.indexOf(x)+7)%25]}.getString("h")
                test(i,q,"none")
                test(i,q,"many",listOf(other,"也说说这件事",h,"嗯"))
                test(i,q,"noise",listOf(h,"我听着呢",other,"接着说"))
                test(i,qs[(i-1)%25].getString("q"),"switch",listOf(h,"说吧"))
            }
        }
        println("finished "+n)
        engineStop(e)
    }
}
