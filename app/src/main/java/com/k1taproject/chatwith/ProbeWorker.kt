package com.k1taproject.chatwith

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

private const val CHANNEL = "probe"
fun probeName(id: Int) = if (id == 1) "background-test" else "background-test-$id"

fun scheduleProbe(context: Context, remote: Boolean, version: Long, id: Int) {
    val work = OneTimeWorkRequestBuilder<ProbeWorker>()
        .setInitialDelay(60, TimeUnit.SECONDS)
        .setConstraints(Constraints.Builder().apply {
            if (remote) setRequiredNetworkType(NetworkType.CONNECTED)
        }.build())
        .setInputData(workDataOf("remote" to remote, "version" to version, "chatId" to id,
            "due" to System.currentTimeMillis() + 60_000))
        .addTag(if (remote) "model" else "local")
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(probeName(id), ExistingWorkPolicy.KEEP, work)
}

class ProbeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val due = inputData.getLong("due", 0)
        val delay = (System.currentTimeMillis() - due).coerceAtLeast(0) / 1000
        val start = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        fun report(text: String) = workDataOf("result" to "$start 启动 · 延迟 ${delay} 秒\n$text")

        val app = applicationContext as ChatApp
        val chatId = inputData.getInt("chatId", 1)
        if (chatId !in app.chatIds) return Result.success()
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "后台测试", NotificationManager.IMPORTANCE_DEFAULT))
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).importance == 0)
            return Result.failure(report("请打开通知权限和后台测试通知"))
        val remote = inputData.getBoolean("remote", false)
        if (remote) {
            // A restarted worker must not repeat a potentially billable call.
            if (runAttemptCount > 0 || delay > 3600) return Result.failure(report("测试中断或过期，未重新请求"))
            try {
                app.store(chatId).reply(inputData.getLong("version", -1))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result.failure(report((e as? ChatError)?.message ?: "模型调用失败，请检查配置"))
            }
        }
        val open = PendingIntent.getActivity(app, chatId, Intent(app, MainActivity::class.java)
            .putExtra("chatId", chatId)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val content = if (remote) "收到一条新消息，点开查看" else "本地通知测试完成，任务延迟 ${delay} 秒"
        val notification = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_chat)
            .setContentTitle("ChatWith").setContentText(content)
            .setContentIntent(open).setAutoCancel(true).build()
        if (chatId in app.chatIds) manager.notify(chatId, notification)
        return Result.success(report(content))
    }
}
