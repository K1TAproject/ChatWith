package com.k1taproject.chatwith
import org.json.JSONObject
import java.sql.DriverManager

suspend fun follow(v:LocalVectors){
    check(output.resolve("follow.jsonl").createNewFile())
    val all=output.resolve("track").readLines().map{JSONObject(it)}.chunked(1000)
    for(r in all.indices) for(t in listOf(50,100,200,500,1000)) withDb { db ->
        val path=output.resolve("snap/role$r-$t.db")
        val rows=mutableListOf<MemoryRow>()
        DriverManager.getConnection("jdbc:sqlite:"+path.toURI()+"?mode=ro").use { sql ->
            val set=sql.createStatement().executeQuery("select number,data,vector from memories where number>0 order by number")
            while(set.next())rows.add(MemoryRow(set.getLong(1),set.getString(2),set.getBytes(3)))
        }
        db.writeMemories(1,rows)
        val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=v)
        val b=e.memories
        b.load()
        val index=all[r].take(t).filter{it.getString("key")!=""}.groupBy{it.getString("key")}
        for((key,entries)in index){
            val q=entries.last().getString("ask")
            val name=key.takeWhile{!it.isDigit()}
            val n=key.drop(name.length).toIntOrNull()?.plus(1)
            val distinct=when(name){
                "日常"->"你记得第"+n+"次读报吗"
                "例外"->"你记得第"+n+"回聚餐的甜酒吗"
                "印象"->"我对团体活动和合作的态度呢"
                else-> ""
            }
            if(distinct=="" && entries.size<2)continue
            fun checkQuery(qry:String,text:String,old:Boolean=false):Map<String,Any>{
                val recall=b.recall(qry,"",RecallMode.HYBRID,1500,"")
                val ok=if(old)recall.block.lines().any{it.contains(text)&&it.contains("已失效")} else recall.picked.any{it.text.endsWith(text)}
                return mapOf("text" to qry,"hit" to ok,"ids" to recall.picked.map{it.id})
            }
            val now=if(distinct!="")checkQuery(distinct,entries.last().getString("text"))else null
            val past=if(entries.size>1 && key!="偏好")checkQuery("以前"+q+"呢",entries[entries.size-2].getString("text"),true)else null
            "follow".write("r" to r,"t" to t,"key" to key,"specific" to now,"past" to past)
        }
        engineStop(e)
    }
}
