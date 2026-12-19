package com.k1taproject.chatwith

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

internal class ArchiveAlarm(context: Context, private val id: Int) {
    private val manager = WorkManager.getInstance(context)
    private val name = "stage-memory-$id"
    private var due = 0L
    private var running = false
    private var removed = false

    @Synchronized fun schedule(at: Long) {
        if (removed || running || at == due) return
        if (at == 0L) manager.cancelUniqueWork(name)
        else enqueue(at, if (due == 0L) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE)
        due = at
    }

    private fun enqueue(at: Long, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<ArchiveWorker>()
            .setInputData(workDataOf("role" to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        manager.enqueueUniqueWork(name, policy, request)
    }

    @Synchronized fun begin() { running = true }
    @Synchronized fun end(at: Long?) {
        running = false
        if (removed || at == null) return
        due = at
        if (at > 0) enqueue(at, ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    @Synchronized fun remove() {
        removed = true
        manager.cancelUniqueWork(name)
    }
}

class ArchiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as ChatApp
        val id = inputData.getInt("role", -1)
        if (id !in app.chatIds) return Result.success()
        val store = app.store(id)
        val alarm = store.alarm ?: return Result.success()
        val auto = store.memories.automatic
        alarm.begin()
        var next: Long? = null
        return try {
            next = auto.checkDue().at
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        } finally {
            alarm.end(next)
            if (next != null) auto.wake()
        }
    }
}
