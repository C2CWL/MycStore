package com.c2cwl.mycstore

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.datastore.preferences.core.Preferences
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.TimeUnit

private val online get() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
private fun Context.manager() = WorkManager.getInstance(this)
private fun workName(key: String) = "check-${key.toByteArray().let { java.util.UUID.nameUUIDFromBytes(it) }}"

fun schedule(context: Context, prefs: Preferences, changed: Boolean) {
    if (!automaticEnabled(prefs)) { context.manager().cancelUniqueWork("periodic"); return }
    val request = PeriodicWorkRequestBuilder<Sweep>(intervalHours(prefs[checkInterval]).toLong(), TimeUnit.HOURS).setConstraints(online).build()
    val policy = if (changed) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
    context.manager().enqueueUniquePeriodicWork("periodic", policy, request)
}

internal fun checkLater(context: Context, key: String, trigger: String, force: Boolean,
                        waits: Int = 0, delayMillis: Long = 0) {
    val request = OneTimeWorkRequestBuilder<Check>().setConstraints(online)
        .setInputData(workDataOf("key" to key, "trigger" to trigger, "force" to force, "waits" to waits))
        .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 3, TimeUnit.MINUTES).build()
    val policy = when {
        waits > 0 -> ExistingWorkPolicy.APPEND_OR_REPLACE
        trigger == "manual" -> ExistingWorkPolicy.REPLACE
        else -> ExistingWorkPolicy.KEEP
    }
    context.manager().enqueueUniqueWork(workName(key), policy, request).result.get()
}

private const val DELAY_TAG = "network-delay-"

private fun fetchRequest(id: String, attempts: Int = 0, delaySeconds: Long = 0, workId: java.util.UUID? = null) =
    OneTimeWorkRequestBuilder<Fetch>().setConstraints(online)
        .apply {
            if (workId != null) setId(workId)
            if (delaySeconds > 0) addTag("$DELAY_TAG$attempts")
        }
        .setInputData(workDataOf("id" to id, "attempts" to attempts))
        .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
        .setInitialDelay(delaySeconds, TimeUnit.SECONDS).build()

// Only edit the delayed successor by UUID. A concurrent pause, manual replacement
// or claim cannot be undone by this update. CONNECTED still gates execution.
internal suspend fun expediteDownloads(context: Context) {
    val dao = context.records()
    val manager = context.manager()
    for (task in dao.tasks()) {
        if (!canExpediteDownload(task.state, task.error)) continue
        for (work in manager.getWorkInfosForUniqueWork(task.id).get()) {
            if (work.state != WorkInfo.State.ENQUEUED && work.state != WorkInfo.State.BLOCKED) continue
            if (work.runAttemptCount != 0) continue
            val attempts = work.tags.firstOrNull { it.startsWith(DELAY_TAG) }
                ?.removePrefix(DELAY_TAG)?.toIntOrNull() ?: continue
            val current = dao.task(task.id) ?: continue
            if (canExpediteDownload(current.state, current.error))
                manager.updateWork(fetchRequest(task.id, attempts, workId = work.id)).get()
        }
    }
}

fun start(context: Context, id: String, replace: Boolean = false) {
    val request = fetchRequest(id)
    context.manager().enqueueUniqueWork(id, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
}

// A replacement worker must not open the same partial file while the old worker
// still owns its socket. Fixed stripes avoid retaining a lock per download forever.
private val transferLocks = Array(64) { Mutex() }
private fun transferLock(id: String) = transferLocks[(id.hashCode() and Int.MAX_VALUE) % transferLocks.size]

suspend fun discard(context: Context, task: Transfer) {
    context.records().deleteTask(task.id)
    context.manager().cancelUniqueWork(task.id)
    transferLock(task.id).withLock { task.cleanup(context) }
}

suspend fun maintain(context: Context) {
    val dao = context.records()
    val tasks = dao.tasks()
    val ids = tasks.map { it.id }.toSet()
    val cutoff = now() - TimeUnit.DAYS.toMillis(7)
    for (task in tasks) {
        if (task.state in listOf("ready", "failed")) {
            if (task.changed < cutoff) discard(context, task)
        } else if (task.state != "paused") start(context, task.id)
    }
    for (dir in listOf("verified", "pending")) {
        File(context.filesDir, dir).listFiles()?.filter {
            it.nameWithoutExtension !in ids && it.lastModified() < cutoff
        }?.forEach { if (dir == "pending" && it.extension == "parts") it.deleteRecursively() else it.delete() }
    }
    context.cacheDir.listFiles()?.filter { it.name.startsWith("download") && it.extension == "part" }?.forEach { it.delete() }
    File(context.cacheDir, "verified").listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
}

private suspend fun notice(context: Context, id: String, text: String, source: String = id) {
    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val channel = if (source == id) "update_alerts" else "download_done"
    val labels = notificationContext(context)
    val name = if (channel == "update_alerts") R.string.update_channel else R.string.done_channel
    manager.createNotificationChannel(NotificationChannel(channel, labels.getString(name), NotificationManager.IMPORTANCE_DEFAULT))
    val intent = Intent(context, MainActivity::class.java).setAction(SHOW_DETAIL).putExtra("key", source)
        .setData(android.net.Uri.Builder().scheme("mycstore").authority("detail").appendPath(source).build())
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val open = PendingIntent.getActivity(context, source.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE)
    val notification = Notification.Builder(context, channel).setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentTitle("MycStore").setContentText(text).setContentIntent(open).setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE).build()
    runCatching { manager.notify(id, 0, notification) }
}

class Sweep(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        checkStep(applicationContext, "periodic", "maintain") { maintain(applicationContext) }
        dispatchChecks(applicationContext, applicationContext.records().sources(), "periodic")
        Result.success()
    }
}

internal suspend fun updateNotice(context: Context, key: String, release: Release) =
    notice(context, key, "${key.address()} · ${release.tag}")

fun candidate(source: Source, release: Release) = release.tag != source.ignored && release.files.isNotEmpty()

class Check(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val key = inputData.getString("key") ?: return@withContext Result.failure()
        runUpdateCheck(applicationContext, key, inputData.getString("trigger") ?: "periodic",
            inputData.getBoolean("force", false), inputData.getInt("waits", 0), runAttemptCount)
    }
}

private class PausedTransfer : Exception()

class Fetch(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString("id") ?: return@withContext Result.failure()
        transferLock(id).withLock {
            try {
                fetch(id)
            } catch (e: CancellationException) {
                // Losing CONNECTED can stop the worker without an IOException.
                withContext(NonCancellable) {
                    val dao = applicationContext.records()
                    val task = dao.task(id)
                    if (task?.state == "running") dao.progress(id, "retry", task.percent, "", now())
                }
                throw e
            }
        }
    }

    private suspend fun fetch(id: String): Result {
        val ctx = applicationContext
        val dao = ctx.records()
        val task = dao.task(id) ?: return Result.success()
        return withDownloadSlots(ctx, task) { slots -> fetch(task, slots) }
    }

    private suspend fun fetch(task: Transfer, slots: DownloadSlots): Result {
        val id = task.id
        val ctx = applicationContext
        val dao = ctx.records()
        var percent = task.percent
        suspend fun update(state: String, error: String = "") = dao.progress(id, state, percent, error, now()) > 0
        val history = task.retryFile(ctx)
        // Manual resume/retry returns the row to queued. Reset under the transfer lock.
        if (task.state == "queued") history.clear()
        if (dao.claim(id, now(), slots.count) == 0) return Result.success()
        val started = dao.task(id)?.takeIf { it.state == "running" } ?: return Result.success()
        val generation = networkGeneration.get()
        val baseline = history.begin(task.savedPayload(ctx), now())
        val progressNotice = try {
            DownloadNotice.create(ctx, started, this.id)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        return try {
            if (fdroidPackage(task.source) != null && !validSignedAsset(task.asset())) throw Problem("repo_update_first")
            val speed = DownloadSpeed()
            download(ctx, task, slots.count, { total -> progressNotice?.update(0, total, preparing = true) }) { received, total, fractions ->
                if (fractions.size == 1) slots.single()
                percent = if (total > 0) (received * 100 / total).toInt() else 0
                val rate = speed.sample(System.nanoTime() / 1_000_000, received)
                if (dao.report(id, received, total, rate, fractions.joinToString(","), fractions.size, percent) == 0)
                    throw PausedTransfer()
                progressNotice?.update(received, total)
            }
            currentCoroutineContext().ensureActive()
            progressNotice?.verifying()
            val source = dao.source(task.source) ?: throw Problem("package")
            if (source.ignored == task.tag) throw Problem("ignored")
            val (info, sha) = inspect(ctx, task, source)
            if (dao.finish(id, info.pkg, info.name, info.code, info.signer, sha, now()) > 0) {
                history.clear()
                dao.inspected(task.source, task.tag, info.code, info.pkg)
                if (source.pkg.isNotEmpty()) dao.verified(task.source, task.file, task.tag, info.code)
                notice(ctx, id, "✓ ${info.pkg} · ${info.name}", task.source)
            }
            Result.success()
        } catch (_: PausedTransfer) { Result.success() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val time = now()
            val limit = (e as? Temporary)?.takeIf { it.reason == "limit" }
            val state = if (limit == null && downloadNetworkError(e)) {
                baseline.failedAttempt(task.savedPayload(ctx).sumOf { it.length() }, time).also(history::save)
            } else baseline
            // Carry the old retry budget across fresh requests, including pre-upgrade chains.
            val previous = inputData.getInt("attempts", if (inputData.getBoolean("continued", false)) 30 else 0)
            val attempt = previous + runAttemptCount
            val retry = state.shouldRetry(e, attempt)
            if (e is Problem && e.reason != "space") {
                percent = 0
                dao.report(id, 0, 0, 0, "", slots.count, 0)
                task.cleanup(ctx)
            }
            if (!update(if (retry) "retry" else "failed", e.reason())) Result.success()
            else if (!retry) Result.failure()
            else if (!downloadNetworkError(e)) Result.retry()
            else {
                // A fresh request has no WorkManager retry backoff. Its initial
                // delay can be removed on connectivity changes without restarting Fetch.
                val delay = when {
                    limit != null -> limitDelaySeconds(state.stalls, limit.waitMillis)
                    ctx.downloadOffline() == true || generation != networkGeneration.get() -> 0L
                    else -> networkRetryDelaySeconds(state.stalls)
                }
                val nextAttempt = if (limit != null) attempt else (attempt + 1).coerceAtMost(5)
                try {
                    ctx.manager().enqueueUniqueWork(id, ExistingWorkPolicy.APPEND,
                        fetchRequest(id, nextAttempt, delay)).result.get()
                    Result.success()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { Result.retry() }
            }
        } finally {
            progressNotice?.close()
            withContext(NonCancellable) { if (dao.task(id) == null) task.cleanup(ctx) }
        }
    }
}
