package com.k1taproject.chatwith
import java.nio.file.Files
suspend fun perf(v:LocalVectors){
    val test=Stress(output,"windows"){checkNotNull(Baseline::class.java.getResourceAsStream("/$BUNDLED_MODEL"))}
    val root=Files.createTempDirectory("r2stress-").toFile()
    try{
        val model=root.resolve("model")
        test.load(model).close()
        val real=test.load(model)
        try {
            for(n in listOf(1000,5000,10000)){
                val folder=root.resolve(n.toString())
                WindowsDb(folder.toPath()).use{db->test.run(n,db,real){folder.resolve("chat.db").length()}}
            }
        } finally{real.close()}
    }finally{root.deleteRecursively()}
}
suspend fun burst(v:LocalVectors){
    val test=Stress(output,"burstWindows"){error("already loaded")}
    withDb { db -> test.burst(db,v) }
}
