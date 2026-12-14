package com.c2cwl.mycstore

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.text.format.Formatter
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

internal const val SHOW_DOWNLOADS = "com.c2cwl.mycstore.SHOW_DOWNLOADS"
private const val PAUSE_DOWNLOAD = "com.c2cwl.mycstore.PAUSE_DOWNLOAD"
private const val CHANNEL = "apk_download_progress"
private fun noticeTag(taskId: String, work: UUID) = "download:$taskId:$work"

internal suspend fun notificationContext(context: Context): Context {
    val languageCode = when (context.settings.data.first()[language]) { 1 -> "zh"; 2 -> "en"; else -> null }
    return if (languageCode == null) context else
        context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(languageCode))
        })
}

internal class DownloadNotice private constructor(
    private val context: Context, private val manager: NotificationManager,
    private val task: Transfer, work: UUID
) {
    private val title = task.asset().name
    private val tag = noticeTag(task.id, work)
    private val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
        .setAction(SHOW_DOWNLOADS)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    private val pause = PendingIntent.getBroadcast(context, 0, Intent(context, DownloadPauseReceiver::class.java)
        .setAction(PAUSE_DOWNLOAD)
        .setData(Uri.Builder().scheme("mycstore").authority("private-download")
            .appendPath(task.id).appendPath(work.toString()).appendPath(task.changed.toString()).build()),
        PendingIntent.FLAG_IMMUTABLE)
    private var lastAt = -1000L
    private var lastPercent = -1

    fun update(received: Long, total: Long, preparing: Boolean = false) {
        val time = SystemClock.elapsedRealtime()
        val percent = if (total > 0) (received.coerceIn(0, total) * 100 / total).toInt() else -1
        if (!preparing && time - lastAt < 1000 && (percent == lastPercent || percent in 0..99)) return
        lastAt = time
        lastPercent = percent
        val message = when {
            preparing -> context.getString(R.string.download_preparing)
            total > 0 -> context.getString(R.string.download_bytes, size(received), size(total), percent)
            else -> context.getString(R.string.download_bytes_unknown, size(received))
        }
        publish(message, percent, preparing || percent < 0)
    }

    fun verifying() = publish(context.getString(R.string.download_verifying), 0, true)

    private fun size(value: Long) = Formatter.formatShortFileSize(context, value.coerceAtLeast(0))

    private fun publish(text: String, percent: Int, indeterminate: Boolean) {
        runCatching {
            val note = Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title).setContentText(text).setContentIntent(open)
                .setOnlyAlertOnce(true).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setProgress(100, percent.coerceAtLeast(0), indeterminate)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.download_pause), pause).build())
                .build()
            manager.notify(tag, 0, note)
        }
    }

    fun close() { runCatching { manager.cancel(tag, 0) } }

    companion object {
        suspend fun create(context: Context, task: Transfer, work: UUID): DownloadNotice? {
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return null
            val manager = context.getSystemService(NotificationManager::class.java) ?: return null
            if (!manager.areNotificationsEnabled()) return null
            val textContext = notificationContext(context)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,
                textContext.getString(R.string.download_channel), NotificationManager.IMPORTANCE_LOW))
            return DownloadNotice(textContext, manager, task, work)
        }
    }
}

class DownloadPauseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PAUSE_DOWNLOAD) return
        val data = intent.data ?: return
        if (data.scheme != "mycstore" || data.authority != "private-download") return
        val path = data.pathSegments
        if (path.size != 3) return
        val taskId = path[0]
        val work = runCatching { UUID.fromString(path[1]) }.getOrNull() ?: return
        val started = path[2].toLongOrNull() ?: return
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (app.records().pauseRun(taskId, started, now()) > 0) {
                    // Cancel this run only. A rapid resume can enqueue a new WorkRequest.
                    WorkManager.getInstance(app).cancelWorkById(work)
                    app.getSystemService(NotificationManager::class.java)?.cancel(noticeTag(taskId, work), 0)
                }
            } catch (_: Exception) {
                // A notification action must not crash the app if storage is unavailable.
            } finally { pending.finish() }
        }
    }
}
