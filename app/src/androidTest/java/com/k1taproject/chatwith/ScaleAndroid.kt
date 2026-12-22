package com.k1taproject.chatwith

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.zip.ZipFile

// Standalone dex in an isolated emulator, no installed or instrumented user app.
object ScaleAndroid {
    @JvmStatic fun main(args:Array<String>) {
        try {
            if(Looper.getMainLooper()==null) Looper.prepareMainLooper()
            val thread=Class.forName("android.app.ActivityThread")
            val base=thread.getMethod("getSystemContext").invoke(thread.getMethod("systemMain").invoke(null)) as Context
            // No installed Application in app_process. Use Android defaults for legacy WAL flags.
            Class.forName("android.database.sqlite.SQLiteCompatibilityWalFlags")
                .getDeclaredMethod("init",String::class.java).apply { isAccessible=true }.invoke(null,"")
            val root=File("/data/local/tmp/cwbench")
            val ctx=object:ContextWrapper(base) {
                override fun getApplicationContext():Context=this
                override fun getDatabasePath(name:String)=root.resolve(name)
                override fun getFilesDir()=root
                override fun getCacheDir()=root
                override fun getNoBackupFilesDir()=root
            }
            ZipFile(root.resolve("base.apk")).use { zip ->
                val test=Scale(root,"android") { zip.getInputStream(zip.getEntry("assets/$BUNDLED_MODEL")) }
                runBlocking {
                    val dir=File(root,"model"+System.nanoTime())
                    test.load(dir).close()
                    val v=test.load(dir)
                    for(n in listOf(50,200,500,1000,5000)) {
                        val file=root.resolve("test"+System.nanoTime()+".db")
                        val db=Room.databaseBuilder(ctx,ChatDatabase::class.java,file.path)
                            .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE).build()
                        try { test.run(n,db.chat(),v) { file.length() } } finally { db.close() }
                    }
                    v.close()
                }
            }
            kotlin.system.exitProcess(0)
        } catch(t:Throwable) { t.printStackTrace(); kotlin.system.exitProcess(1) }
    }
}
