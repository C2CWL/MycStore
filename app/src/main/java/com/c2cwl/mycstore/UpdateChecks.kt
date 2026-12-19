package com.c2cwl.mycstore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.room.withTransaction
import androidx.work.ListenableWorker.Result
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val lastSuccessKey = longPreferencesKey("checks:last-success")
private val lastAttemptKey = longPreferencesKey("checks:last-attempt")
private const val FOREGROUND_INTERVAL = 2 * 60_000L
private val foregroundLock = Mutex()

internal fun shouldCheckOnForeground(enabled: Boolean, lastSuccess: Long, lastAttempt: Long, now: Long): Boolean {
    fun stale(time: Long) = time <= 0 || time > now || now - time >= FOREGROUND_INTERVAL
    return enabled && stale(lastSuccess) && stale(lastAttempt)
}

internal fun shouldNotify(before: Release?, after: Release, source: Source) =
    candidate(source, after) && (before == null || before.tag != after.tag || !candidate(source, before))

internal fun checkGroups(rows: List<Source>) = rows.groupBy { row ->
    fdroidRepoId(row.key)?.let { "repo|$it" } ?: row.key
}

internal fun FdroidSnapshot.byPackage() = apps.associateBy { it.packageName }

internal suspend fun checkStep(context: Context, trigger: String, key: String, block: suspend () -> Unit) {
    try { block() }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { CheckLog.write(context, trigger, key, "error:${e.reason()}") }
}

internal suspend fun foregroundChecks(context: Context) {
    if (!foregroundLock.tryLock()) return
    try {
        var due = false
        context.settings.edit {
            val time = now()
            due = shouldCheckOnForeground(refreshOnOpenEnabled(it), it[lastSuccessKey] ?: 0L, it[lastAttemptKey] ?: 0L, time)
            if (due) it[lastAttemptKey] = time
        }
        if (due) dispatchChecks(context, context.records().sources(), "foreground")
    } finally {
        foregroundLock.unlock()
    }
}

internal suspend fun dispatchChecks(context: Context, rows: List<Source>, trigger: String, all: Boolean = trigger != "manual") {
    val selected = preferredSources(context.settings.data.first())
    val active = rows.filter { it.allowedUpdate(selected) }
    // Independent workers can retry for hours. Report dispatch start, never a single row's finish.
    if (active.isNotEmpty()) context.settings.edit {
        val time = now()
        if (all) it[fullRound] = time
        if (trigger != "foreground") it[lastAttemptKey] = time
    }
    val manual = trigger == "manual"
    for ((group, members) in checkGroups(active)) {
        // Detail checks must not replace a pending check of the whole repository.
        val key = if (manual && rows.size == 1) members.single().key else group
        checkStep(context, trigger, key) { checkLater(context, key, trigger, manual) }
    }
}

// Keep publication ordered even when Discover and a detail check overlap a sweep.
private val roundLocks = Array(32) { Mutex() }
internal suspend fun <T> withRepoRound(id: String, block: suspend () -> T): T =
    roundLocks[(id.hashCode() and Int.MAX_VALUE) % roundLocks.size].withLock { block() }

private suspend fun Context.activeSource(key: String): Source? {
    val row = records().source(key) ?: return null
    return row.takeIf { it.allowedUpdate(preferredSources(settings.data.first())) }
}

private suspend fun commitRelease(
    context: Context, key: String, trigger: String, report: IndexReport? = null,
    resolve: (Source, PrereleasePolicy) -> Release?
): Boolean {
    val dao = context.records()
    currentCoroutineContext().ensureActive()
    return withContext(NonCancellable) {
        val saved = LibraryDb.open(context).withTransaction {
            val row = context.activeSource(key) ?: return@withTransaction null
            val policy = context.settings.data.first().policy(key)
            val release = resolve(row, policy)?.takeIf { it.matchesPolicy(policy) }
            val before = row.latest()
            if (!row.allowedUpdate(preferredSources(context.settings.data.first()))) return@withTransaction null
            dao.saveSelection(key, release)
            before to release
        }
        if (saved == null) {
            CheckLog.write(context, trigger, key, "skipped-preferred", report)
            return@withContext false
        }
        val (before, release) = saved
        val current = context.activeSource(key)
        val result = when {
            current == null || current.latest() != release -> "skipped-preferred"
            release != null && shouldNotify(before, release, current) -> {
                updateNotice(context, key, release)
                "notified"
            }
            before == release -> "unchanged"
            else -> "updated"
        }
        CheckLog.write(context, trigger, key, result, report)
        true
    }
}

private suspend fun recordSuccess(context: Context, trigger: String, key: String) {
    checkStep(context, trigger, key) { context.settings.edit { it[lastSuccessKey] = now() } }
}

private suspend fun checkError(context: Context, trigger: String, key: String, e: Exception,
                               report: IndexReport? = null, wait: Long = 0, retry: Int = 0) {
    if (context.activeSource(key) == null) {
        CheckLog.write(context, trigger, key, "skipped-preferred", report)
        return
    }
    val reason = (e as? Problem)?.reason ?: e.reason()
    CheckLog.write(context, trigger, key, "error:$reason", report, wait, retry)
    context.records().error(key, e.reason())
}

internal suspend fun applySnapshot(context: Context, id: String, report: IndexReport, rows: List<Source>, trigger: String) {
    if (rows.isEmpty()) {
        CheckLog.write(context, trigger, "repo|$id", "unchanged", report)
        return
    }
    val apps = report.snapshot.byPackage()
    var recorded = false
    for (row in rows) {
        try {
            val saved = commitRelease(context, row.key, trigger, report) { current, policy ->
                val pkg = fdroidPackage(validateKey(current.key)) ?: throw Problem("package")
                signedRelease(context, apps[pkg] ?: throw Problem("repo_app"), current, policy)
            }
            if (saved && !recorded) {
                recordSuccess(context, trigger, row.key)
                recorded = true
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { checkError(context, trigger, row.key, e, report) }
    }
}

internal fun checkWait(waitMillis: Long, waits: Int): Long? =
    if (waitMillis > 0 && waits < 6) waitMillis.coerceIn(60_000L, 6 * 3600_000L) else null

internal suspend fun runUpdateCheck(
    context: Context, key: String, trigger: String, force: Boolean, waits: Int, attempt: Int
): Result {
    val group = key.startsWith("repo|")
    val id = if (group) key.address() else fdroidRepoId(key)
    val dao = context.records()
    val selected = preferredSources(context.settings.data.first())
    val rows = (if (group) dao.sources().filter { fdroidRepoId(it.key) == id } else listOfNotNull(dao.source(key)))
        .filter { it.allowedUpdate(selected) }
    if (rows.isEmpty()) {
        CheckLog.write(context, trigger, key, "skipped-preferred")
        return Result.success()
    }
    return try {
        if (id != null) {
            withRepoRound(id) {
                val repo = FdroidCatalog.repos(context).firstOrNull { it.id == id } ?: throw Problem("repo_missing")
                val report = syncedFdroidReported(context, repo, force)
                applySnapshot(context, id, report, rows, trigger)
            }
        } else {
            val release = Catalog.latest(context, key)
            if (commitRelease(context, key, trigger) { _, _ -> release }) recordSuccess(context, trigger, key)
        }
        Result.success()
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        val wait = when {
            e !is Temporary -> 0L
            e.waitMillis > 0 -> e.waitMillis
            e.reason == "limit" && key.startsWith("GitHub|") ->
                ((context.settings.data.first()[blockedUntil] ?: 0L) - now()).coerceAtLeast(0L)
            else -> 0L
        }
        val delay = checkWait(wait, waits)
        val retry = wait == 0L && retryable(e, attempt)
        for (row in rows) checkError(context, trigger, row.key, e, wait = delay ?: wait,
            retry = if (wait > 0) waits else attempt)
        when {
            delay != null -> {
                checkStep(context, trigger, key) { checkLater(context, key, trigger, force, waits + 1, delay) }
                Result.success()
            }
            retry -> Result.retry()
            else -> Result.failure()
        }
    }
}
