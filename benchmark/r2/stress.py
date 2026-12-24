from pathlib import Path
def read(f):return f.read_text(encoding='utf8')
p=Path('benchmark/r2');out=Path('.local/r2/android');out.mkdir(exist_ok=True,parents=True)
k=Path('com/k1taproject/chatwith')
s=read(Path('shared/src/memoryTest/kotlin')/k/'Scale.kt')
s=s[:s.index('class Synthetic')]+s[s.index('class Scale'):]
s=s.replace('class Scale(', 'class Stress(').replace('val queries=dir.resolve("queries").readLines()', 'val queries=dir.resolve("queries").readLines().filterIndexed{i,_->i%3==0}')
s=s.replace('        db.writeMemories(1,rows)','''        val retired = (1..n/2).map { j ->
            val record=JSONObject(rows[j-1].data).put("id",n+1+j).put("active",false)
            val rev=record.getJSONArray("history")
            repeat(4){i->rev.put(JSONObject(rev.getJSONObject(0).toString()).put("version",i+2).put("active",false))}
            MemoryRow((n+1+j).toLong(),record.toString(),null)
        }
        db.writeMemories(1,rows+retired)''')
s=s.replace('book.items.value.last().copy(active=false)','book.items.value[n].copy(active=false)').replace('size==n+1','size==n+1+n/2')
s=s.replace('        val engine=ChatEngine(db,Synthetic(),mock,vectors=vectors)','''        val startEngine=ChatEngine(db,Synthetic(),mock,vectors=vectors)
        startEngine.memories.load()
        withTimeout(30000){ startEngine.memories.items.first{r->r.count{it.vector!=null}>=12} }
        val atStop=startEngine.memories.items.value.count{it.vector!=null}
        startEngine.memories.stop()
        delay(250)
        emit(n,"restart",atStop)
        val engine=ChatEngine(db,Synthetic(),mock,vectors=vectors)''')
s=s.replace('        book.rebuildIndex()',read(p/'extraStress.txt')+'\n        val rebuilding=now()\n        book.rebuildIndex()')
s=s.replace('        book.stop()','        emit(n,"rebuilt",elapsed(rebuilding),rss())\n        book.stop()')
s=s.replace('emit(n,"read",elapsed(st),rss())','emit(n,"read",elapsed(st),rss())')
s=s.replace('withTimeout(900000L)','withTimeout(360000L)')
i=s.index("        // race start")
j=s.index("        val rebuilding=",i)
races=s[i:j]
s=(s[:i]+s[j:]).replace("        book.stop()",races+"        book.stop()")
s=s.replace("    suspend fun run(",read(p/'burst.txt')+"\n    suspend fun run(")
(out/'Stress.kt').write_text(s,encoding='utf8')
a=read(Path('app/src/androidTest/java')/k/'ScaleAndroid.kt').replace('ScaleAndroid','StressAndroid').replace('Scale(root','Stress(root').replace('cwbench','cwr2').replace('50,200,500,1000,5000','1000,5000,10000')
a=a.replace('val test=Stress(root,"android")','val burst=args.isNotEmpty()\n                val test=Stress(root,if(burst)"burstAndroid" else "android")').replace('try { test.run','try { if(burst){test.burst(db.chat(),v);break} else test.run')
(out/'StressAndroid.kt').write_text(a,encoding='utf8')
Path('.local/r2/src/Stress.kt').write_text(s,encoding='utf8')

