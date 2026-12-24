from pathlib import Path
import sys,zipfile,hashlib
out=Path('.local/r2');src=out/'src';src.mkdir(exist_ok=True,parents=True)
base=Path('shared/src/jvmAndroidMain/kotlin/com/k1taproject/chatwith')
def load(f):return Path(f).read_text(encoding='utf8')
def write(name,text):(src/name).write_text(text,encoding='utf8')
for f,h in [('gold','58e0be1cc88fcac848f303b8b9d0b6b40e89ea95b266e5ce1dcbf68abe1d997d'),('corpus','680ee8528bc0f688f126d1bee3af1dbe39272d6af76b1fa9179530c7a864edf1')]:
 assert hashlib.sha256((out/f).read_bytes()).hexdigest()==h
a=load('benchmark/Baseline.kt').split('object Baseline {')[0].replace('bench025','r2')
write('Tools.kt',a+'''object Baseline {
 @JvmStatic fun main(args:Array<String>)=runBlocking {
  val root=Files.createTempDirectory("r2-").toFile()
  val v=model(root)
  try {when(args.single()){
   '''+'\n'.join('"'+n+'" -> '+fn+'(v)'for n,fn,file in [('blind','blind','Blind'),('ops','opsTest','Ops'),('life','life','Life'),('paid','paid','Live'),('perf','perf','Perf'),('control','control','Control'),('burst','burst','Perf'),('follow','follow','Follow')] if Path('benchmark/r2/'+file+'.kt').exists())+'''
   else -> error("mode")
  }} finally{ v.close();root.deleteRecursively() }
  Unit
 }
}
''')
# Generate a probe from the exact shared sources. Trace scores before and after each gate.
a=load(base/'Ranking.kt').split('private val tokens')[1]
a='private val tokens'+a
a=a.replace('internal data class Match(val note: Memory, val score: Double, val reason: String, val skip: String?)','')
a=a.replace('val candidates =','''val kw=top(lex);val ve=top(semantic)
    if(variant=="H" || variant=="K"){trace["kw"]=kw.map{notes[it].id};trace["ve"]=ve.map{notes[it].id}}
    val candidates =''').replace('(top(lex) + top(semantic)','(kw + ve')
a=a.replace('val score = relevance','val original = relevance').replace('val weak = when','''fun rrf(ids:List<Int>)=ids.indexOf(i).let{if(it<0)0.0 else 1.0/(9+it)}
        val score=when(variant){"V"->sim;"R"->rrf(kw)+rrf(ve);else->original}
        if(variant in listOf("K","H")) factors[note.id]=listOf(bm,sim,owner,match,revision,score,lexicalWeight,meaning,age,hits[i],exact[i])
        val weak = when''')
a=a.replace('pinned -> null','''variant=="V" && i !in ve -> "非向量"
            variant in listOf("V","R","Raw")->null
            pinned -> null''').replace('weak ->','weak && variant!="Loose" ->').replace('!stage && !direct && now','variant!="Warm" && !stage && !direct && now')
a=a.replace('if (it.skip != null || stage','if (variant in listOf("V","R","Raw") || it.skip != null || stage').replace('else if (it.score < best','else if (variant!="Loose" && it.score < best').replace('else if (++accepted > limit)','else if (variant!="Wide" && ++accepted > limit)')
a=a.replace('val ranked = candidates.map','val ranked = candidates.map')
r=load(base/'Recall.kt')
r='internal fun MemoryBook.recall'+r.split('internal fun MemoryBook.recall')[1]
r=r.replace('val chosen =','''trace["rank"]=matches.map{it.note.id}
    val chosen =''').replace('if (skip != null) {','if (skip != null) { drops[note.id]=skip;').replace('if (reason == null) {','if(reason!=null)drops[note.id]=reason\n        if (reason == null) {')
write('Observer.kt','''package com.k1taproject.chatwith
import kotlin.math.*
import org.json.JSONObject
internal class Observer(val variant:String) {
 val trace=mutableMapOf<String,Any>()
 val drops=mutableMapOf<Long,String>()
 val factors=mutableMapOf<Long,List<Any>>()
'''+a+r+'}\n')

if Path('benchmark/r2/Live.kt').exists():
 a=load('benchmark/Paid.kt').split('// Follow the specific unsupported')[0]
 a=a.replace('private class Meter','internal class Meter').replace('private class Scenario','internal class Scenario')
 a=a.replace('count<200','count<520').replace('val meter=Meter()', '''check(System.getenv("CW_R2_PAID")=="YES")
    val legacy=java.util.zip.ZipFile("benchmark/reference025.zip")
    val notes=legacy.getInputStream(legacy.getEntry("notes")).bufferedReader().readLines()
    val questions=legacy.getInputStream(legacy.getEntry("queries")).bufferedReader().readLines().map{it.substringAfter('\\t')}
    legacy.close()
    val meter=Meter()''')
 a=a.replace('val jobs=mutableListOf<Job>()','''extra(meter,v,::scenario)
    scalePaid(meter,v)
    val jobs=mutableListOf<Job>()''')
 a=a.replace('"before" to prev)','"before" to if(id.startsWith("B"))emptyList() else prev)')
 a=a.replace('cost+=charge-reserve;', 'cost+=charge-reserve;log(label,"budget","remainingWithReservations" to 2.0-cost);')
 a=a.replace('log(label,"start"', 'log(label,"start"')
 write('PaidR2.kt',a)
 assert hashlib.sha256(Path("benchmark/r2/chains.txt").read_bytes()).hexdigest()=="67450e6d1e5ace6ab7a351f325e5faa149954861dcf951b2387bbafa35d96837"


exec(load("benchmark/r2/stress.py"))
