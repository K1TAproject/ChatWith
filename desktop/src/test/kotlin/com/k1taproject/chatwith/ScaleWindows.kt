package com.k1taproject.chatwith

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files

object ScaleWindows {
    @JvmStatic fun main(args:Array<String>) = runBlocking {
        val test=Scale(File(".local/bench025"),"windows") { checkNotNull(javaClass.getResourceAsStream("/$BUNDLED_MODEL")) }
        val root=Files.createTempDirectory("cw-scale-").toFile()
        try {
            val model=root.resolve("model")
            test.load(model).close()
            val v=test.load(model)
            try {
                for(n in listOf(50,200,500,1000,5000)) {
                    val folder=root.resolve(n.toString())
                    WindowsDb(folder.toPath()).use { db -> test.run(n,db,v) { folder.resolve("chat.db").length() } }
                }
            } finally { v.close() }
        } finally { root.deleteRecursively() }
        Unit
    }
}
