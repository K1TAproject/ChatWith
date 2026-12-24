package com.k1taproject.chatwith

import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

suspend fun checks(v: LocalVectors) {
    check(output.resolve("checks.jsonl").createNewFile())
    fun record(name:String, ok:Boolean, details:Any) = "checks".write("name" to name,"pass" to ok,"details" to details)
    suspend fun amend(label:String, source:String, revised:String, grade:(List<Memory>)->Boolean) = withDb { db ->
        val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=v)
        val book=e.memories
        try {
            book.load()
            val old="用户上个月退掉了一张火车票"
            for((i,t) in listOf(old,source).withIndex()){
                val row=Message(role="user",text=t)
                val ids=db.insert(listOf(row))
                val op=JSONObject().put("op",if(i==0)"CREATE" else "UPDATE").put("text",if(i==0)t else revised)
                if(i>0)op.put("id",1)
                val raw=JSONObject().put("messages",listOf("嗯")).put("memories",listOf(op))
                book.gate.withLock {
                    val ch=book.prepare(operations(raw.toString(),""),book.items.value,listOf(row.copy(id=ids.first())),false)
                    book.commit(ch.rows)
                }
            }
            val rows=book.items.value
            record(label,grade(rows),rows.map{listOf(it.text,it.proof,it.sources)})
        } finally { engineStop(e) }
    }
    amend("原因补充","我退票是因为临时加班","用户上个月因临时加班退掉了一张火车票"){
        it.singleOrNull()?.let{m->m.revision==2 && m.proof?.confirmed==true && "临时加班" in m.text && m.sources.size==2}==true
    }
    amend("禁止新增无据金额","我退票是因为临时加班","用户上个月因临时加班退掉了一张火车票，损失800元"){
        it.none{m->"800" in m.text && m.proof?.confirmed==true}
    }
    amend("独立保留真实补充","我退票是因为临时加班","用户临时加班"){
        it.any{m->"火车票" in m.text} && it.any{m->"临时加班" in m.text && 1L in m.proof?.related.orEmpty()}
    }
    amend("弱原因单独留存","我可能因为临时加班退票","用户上个月因临时加班退掉了一张火车票"){
        it.any{m->m.proof?.confirmed==true && "加班" !in m.text} && it.any{m->m.proof?.confirmed==false && "加班" in m.text}
    }
    withDb { db ->
        val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=v)
        try {
            val b=e.memories
            b.load()
            suspend fun write(source:String,vararg claims:String){
                val row=Message(role="user",text=source)
                val id=db.insert(listOf(row)).first()
                val j=JSONObject().put("messages",listOf("嗯")).put("memories",claims.map{mapOf("op" to "CREATE","text" to it)})
                b.gate.withLock {b.commit(b.prepare(operations(j.toString(),""),b.items.value,listOf(row.copy(id=id)),false).rows)}
            }
            write("我吃馄饨不放葱，妹妹吃馄饨加很多葱","用户吃馄饨不放葱","用户妹妹吃馄饨加很多葱")
            val subjects=b.items.value.map{it.proof?.subject}
            record("多主体",subjects==listOf("用户","妹妹") && b.items.value.all{it.proof?.confirmed==true},subjects)
            write("不是压力锅，另外那口锅借给谁了","大姨那口漏气的锅不是压力锅")
            record("纠正指代不改事实",b.items.value.none{"压力锅" in it.text},b.items.value.map{it.text})
            write("我之前说错了，辞职的是小陈","辞职的是小陈")
            record("真实纠正保留",b.items.value.any{"小陈" in it.text && it.proof?.confirmed==true},b.items.value.map{it.text})
        } finally {engineStop(e)}
    }
    withDb { db ->
        val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=v)
        try {
            e.memories.seedRows(listOf("周老师的鹦鹉叫云朵","金老师的鹦鹉叫果仁").mapIndexed{i,t->Memory(id=i+1L,text=t).revised("录入")})
            db.insert(listOf("周老师的鹦鹉","听着呢","嗯嗯","真好","哈哈","继续").mapIndexed{i,t->Message(role=if(i==0)"user" else "assistant",text=t,latencyMs=if(i==1)700 else null)})
            val r=e.preview("它叫什么名字").recall!!
            record("跨多气泡话题",r.selected.any{"云朵" in it} && r.selected.none{"果仁" in it},r.selected)
        }finally{engineStop(e)}
    }
}
