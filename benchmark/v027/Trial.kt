package com.k1taproject.chatwith

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.file.Files
import org.json.JSONObject

object Trial {
    @JvmStatic fun main(args:Array<String>)=runBlocking {
        val dir=Files.createTempDirectory("cw027-vectors").toFile()
        val vectors=model(dir)
        try {
            if(args.single()=="check") { checks(vectors); compareSelection(vectors,offline=true) }
            else if(args.single()=="life") life(vectors)
            else if(args.single()=="--verified-selection") compareSelection(vectors)
            else if(args.single()=="offline") {
                opsTest(vectors)
                withDb { db ->
                    val e=ChatEngine(db,Synthetic(),ChatApi(),vectors=vectors)
                    try {
                        val cached=output.resolve("vectors").exists() && output.resolve("version").readText()==vectors.version
                        e.memories.seedRows(if(cached) indexed(5000) else corpus(5000))
                        check(output.resolve("negative.jsonl").createNewFile())
                        for(q in qs.filter { it.getString("c")=="无关" }) {
                            val v=e.preview(q.getString("q"),RecallMode.HYBRID).recall!!
                            "negative".write("i" to q.getInt("num"), "items" to v.selected,"tokens" to v.tokens)
                        }
                    } finally { engineStop(e) }
                }
            } else {
                check(args.single()=="--verified-paid")
                val plan=output.resolve("plan.jsonl").readLines().map{JSONObject(it)}
                val chains=java.io.File("benchmark/v027/chains.jsonl").readLines().map{JSONObject(it)}
                check(plan.size==120 && chains.size==21)
                val prior=output.resolve("selection-live.jsonl").readLines().map{JSONObject(it)}
                val starts=prior.filter{it.getString("type")=="start"}
                val done=prior.filter{it.getString("type")=="usage"}.associateBy{it.getString("id")}
                check(starts.size<=10)
                val meter=Meter("live.jsonl", starts.sumOf{done[it.getString("id")]?.getDouble("charge")
                    ?: it.getDouble("reserve")},starts.size)
                val gate=Semaphore(6)
                coroutineScope {
                    for(chain in chains) launch(Dispatchers.IO) {
                        gate.withPermit {
                            withDb { db ->
                                val s=Scenario(db,meter,vectors)
                                val id=chain.getString("id")
                                val q=chain.getJSONArray("turns")
                                try {
                                    s.ready()
                                    if(chain.has("seed")) s.seed(chain.getString("seed"))
                                    repeat(3) { s.chat("$id-$it",q.getString(it)) }
                                    s.archive("$id-stage")
                                    s.engine.clear()
                                    s.chat("$id-ask",q.getString(3),RecallMode.HYBRID)
                                } finally { engineStop(s.engine) }
                            }
                        }
                    }
                    for(x in plan) launch(Dispatchers.IO) {
                        gate.withPermit {
                            val id=x.getString("id")
                            try {
                                meter.api{id}.request(Profile(budget=2200),"offline-placeholder",x.getJSONObject("context"),0,archive=false)
                            } catch (err:Exception) {
                                meter.log(id,"error","exception" to err.javaClass.simpleName)
                            }
                        }
                    }
                }
            }
        } finally { vectors.close();dir.deleteRecursively() }
        Unit
    }
}
