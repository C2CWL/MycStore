package com.c2cwl.mycstore

import android.app.Activity
import android.app.Application
import android.net.Uri
import androidx.datastore.preferences.core.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.google.mlkit.nl.translate.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class StoreModel(private val app: Application) : AndroidViewModel(app) {
    val dao = app.records()
    val inspected = dao.watchInspected()
    val notificationDismissed = MutableStateFlow(false)
    val notificationRequested = MutableStateFlow(false)
    val tasks = dao.watchTasks()
    val prefs = app.settings.data
    val message = MutableStateFlow("")
    val lookup = MutableStateFlow<Pair<String, Release?>?>(null)
    val loading = MutableStateFlow(false)
    val epoch = MutableStateFlow(0)
    internal val versions = VersionCache()
    // Quota and progress updates must not cause a package-manager scan on every request.
    private val policies = prefs.distinctUntilChangedBy { settings ->
        settings.asMap().filterKeys { it.name.startsWith("prerelease:") }
    }
    val sources = combine(dao.watchSources(), policies, epoch) { rows, settings, _ ->
        rows.map { row ->
            val release = row.latest() ?: return@map row
            val local = row.updatePackage()?.let { pkg -> runCatching { installed(app, pkg) }.getOrNull() }
            if (release.matchesPolicy(settings.policy(row.key)) &&
                !row.knownDowngrade(release, local)) row else row.copy(release = "")
        }
    }.flowOn(Dispatchers.IO).shareIn(viewModelScope, SharingStarted.WhileSubscribed(), replay = 1)
    internal val pending = MutableStateFlow<List<RestoredSource>?>(null)
    val installing = MutableStateFlow(false)
    val vaultInfo = MutableStateFlow(false to "")
    private val fdBrowser = MutableStateFlow(FdroidUiState())
    internal val fdState = fdBrowser.asStateFlow()
    private val fdOperations = Mutex()
    private val sourceSwitch = Mutex()

    init {
        action {
            prefs.map(::preferredSources).distinctUntilChanged().collect { picked ->
                fdBrowser.update { it.copy(selected = picked) }
            }
        }
    }

    private fun action(body: suspend () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        try { body() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { message.value = e.reason() }
    }

    private val settingLock = Mutex()
    private val startup = action {
        // Preserve explicit choices. An existing DB (even empty), legacy subscriptions,
        // or any saved preference means an untouched switch previously meant off.
        val used = (app as? DownloadApplication)?.hadLibrary != false ||
            app.getSharedPreferences("sources", 0).contains("repos")
        var initialized = false
        val saved = app.settings.edit {
            initialized = it[automatic] == null
            if (initialized) it[automatic] = initialAutomatic(it, used)
            // Inherit the previous foreground choice once, then keep both switches independent.
            if (it[refreshOnOpen] == null) it[refreshOnOpen] = refreshOnOpenEnabled(it)
        }
        schedule(app, saved, initialized)
        checkStep(app, "foreground", "migrate") { migrate(app, dao) }
        checkStep(app, "foreground", "maintain") { maintain(app) }
        if (saved[shizuku] == true && saved[installer] == null) app.settings.edit {
            if (it[installer] == null) it[installer] = "auto"
        }
    }

    init {
        action { readVault() }
    }

    fun <T> setting(key: Preferences.Key<T>, value: T) = action {
        startup.join()
        settingLock.withLock {
            val saved = app.settings.edit { it[key] = value }
            if (key == automatic || key == checkInterval) schedule(app, saved, true)
        }
    }

    internal fun loadVersions(source: Source, retry: Boolean = false) = action {
        versions.load(app, source, retry)
    }

    internal fun setPolicy(key: String, policy: PrereleasePolicy) = action {
        sourceSwitch.withLock {
            if (dao.source(key) != null) app.settings.edit { it[prereleaseKey(key)] = policy.name }
        }
    }

    fun discover(kind: String, text: String, preview: Boolean) {
        if (!loading.compareAndSet(false, true)) return
        lookup.value = null
        action {
            try {
                val key = sourceKey(kind, text, preview)
                try {
                    val result = Catalog.latest(app, key)
                    if (fdroidPackage(key) != null) fdOperations.withLock {
                        val repo = FdroidCatalog.repos(app).firstOrNull { it.id == fdroidRepoId(key) }
                        if (repo != null) FdroidCatalog.cached(app, repo)?.let { publishCatalog(repo, it) }
                    }
                    lookup.value = key to result
                } catch (e: Problem) {
                    CheckLog.write(app, "discover", key, "error:${e.reason}")
                    throw e
                }
            } finally { loading.value = false }
        }
    }

    internal fun loadFdroid() = action {
        fdOperations.withLock {
            if (!fdBrowser.value.initialized) readFdroid()
        }
    }

    private suspend fun readFdroid() {
        val repos = FdroidCatalog.repos(app)
        val entries = repos.associate { repo -> repo.id to FdroidCatalog.cached(app, repo) }
        fdBrowser.update { old ->
            old.copy(repos = repos, apps = entries.values.filterNotNull().flatMap { it.apps },
                timestamps = entries.mapNotNull { (id, snapshot) -> snapshot?.let { id to it.timestamp } }.toMap(),
                initialized = true)
        }
    }

    private fun publishCatalog(repo: FdroidRepo, snapshot: FdroidSnapshot) {
        fdBrowser.update { old ->
            old.copy(apps = old.apps.filterNot { it.repo.id == repo.id } + snapshot.apps,
                timestamps = old.timestamps + (repo.id to snapshot.timestamp))
        }
    }

    internal fun syncFdroid(repo: FdroidRepo) = action {
        if (!fdBrowser.value.initialized) fdOperations.withLock {
            if (!fdBrowser.value.initialized) readFdroid()
        }
        while (true) {
            val state = fdBrowser.value
            if (repo.id in state.syncing) return@action
            if (fdBrowser.compareAndSet(state, state.copy(syncing = state.syncing + repo.id,
                    errors = state.errors - repo.id))) break
        }
        try {
            withRepoRound(repo.id) {
                val report = syncedFdroidReported(app, repo, true)
                val snapshot = report.snapshot
                fdOperations.withLock {
                    if (repo !in FdroidCatalog.repos(app)) return@withRepoRound
                    publishCatalog(repo, snapshot)
                    message.value = "repo_synced"
                }
                checkStep(app, "discover", "repo|${repo.id}") {
                    applySnapshot(app, repo.id, report, dao.sources().filter { fdroidRepoId(it.key) == repo.id }, "discover")
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            CheckLog.write(app, "discover", "repo|${repo.id}", "error:${e.reason()}", waitMillis = (e as? Temporary)?.waitMillis ?: 0)
            fdBrowser.update { it.copy(errors = it.errors + (repo.id to e.reason())) }
        } finally {
            fdBrowser.update { it.copy(syncing = it.syncing - repo.id) }
        }
    }

    internal fun addFdroidRepo(name: String, url: String, fingerprint: String) = action {
        fdOperations.withLock {
            FdroidCatalog.add(app, name, url, fingerprint)
            readFdroid()
            message.value = "repo_added"
        }
    }

    internal fun removeFdroidRepo(repo: FdroidRepo) = action {
        fdOperations.withLock {
            if (repo.builtIn) return@withLock
            if (repo.id in fdBrowser.value.syncing) throw Problem("busy")
            if (dao.sources().any { it.key.startsWith("$FDROID_REPO_KIND|") &&
                    parseFdroidSource(it.key.address())?.first == repo.id }) throw Problem("repo_in_use")
            FdroidCatalog.remove(app, repo)
            fdBrowser.update { it.copy(errors = it.errors - repo.id) }
            readFdroid()
            message.value = "saved"
        }
    }

    internal fun selectFdroid(
        appEntry: FdroidApp, version: FdroidVersion? = null, download: Boolean = false,
        done: (String) -> Unit = {}
    ) = action { selectFdroidEntry(appEntry, version, download, done) }

    private suspend fun selectFdroidEntry(
        appEntry: FdroidApp, version: FdroidVersion?, download: Boolean,
        done: ((String) -> Unit)?, scanned: ScanRow? = null
    ) {
        fdOperations.withLock {
            sourceSwitch.withLock {
                val repo = FdroidCatalog.repos(app).firstOrNull { it == appEntry.repo } ?: throw Problem("repo_missing")
                // The batch has just re-read this repository's validated cache once for all selected packages.
                val entry = if (scanned != null) appEntry else
                    FdroidCatalog.cached(app, repo)?.apps?.firstOrNull { it.packageName == appEntry.packageName }
                        ?: throw Problem("repo_app")
                val rows = dao.sources().filter { it.updatePackage() == entry.packageName }
                val preferred = preferredSources(prefs.first())[entry.packageName]
                val key = fdroidSourceKey(repo.id, entry.packageName)
                val current = dao.source(key)
                val policy = prefs.first().policyFor(key, current)
                val local = installed(app, entry.packageName)
                if (scanned != null) {
                    if (rows.isNotEmpty()) throw Problem("busy")
                    if (!scanned.similar && local?.signer != scanned.local.signer) throw Problem("signer")
                }
                val previous = rows.firstOrNull { it.key == preferred }
                val previousIndexSigner = previous?.indexFile()?.signers.orEmpty()
                    .sorted().joinToString("\n")
                val reference = local?.signer ?: previous?.signer?.takeIf(String::isNotEmpty)
                    ?: previousIndexSigner.takeIf(String::isNotEmpty)
                    ?: rows.map { it.signer }.filter(String::isNotEmpty).distinct().singleOrNull()
                    ?: current?.signer.orEmpty()
                if (reference.isNotEmpty() && current?.signer?.let { it.isNotEmpty() && it != reference } == true)
                    throw Problem("signer")
                val (latest, selected) = pickFdroid(entry.versions, ::fdroidCompatible, reference,
                    current?.boundVariant(), version, download, local?.code, policy)
                val queued = LibraryDb.open(app).withTransaction {
                    dao.add(listOf(Source(key)))
                    dao.saveSelection(key, latest?.let { entry.toRelease(it) }?.takeIf {
                        it.matchesPolicy(policy) && !it.olderThan(local, signed = true)
                    })
                    val transfer = if (download) {
                        if (selected == null) throw Problem("repo_variant")
                        if (local != null && selected.code < local.code) throw Problem("downgrade")
                        val release = entry.toRelease(selected)
                        val file = release.files.single()
                        if (current?.pkg?.isNotEmpty() == true && variant(file.name, release.tag) != current.variant)
                            throw Problem("package")
                        val task = Transfer(source = key, tag = release.tag, file = file.json().toString())
                        if (!dao.enqueueRepoVersion(task)) throw Problem("busy")
                        task
                    } else null
                    if (current == null) app.settings.edit { it[prereleaseKey(key)] = policy.name }
                    transfer
                }
                try {
                    rememberSource(app, entry.packageName, key)
                } catch (e: Exception) {
                    if (queued != null) withContext(NonCancellable) { dao.deleteTask(queued.id) }
                    throw e
                }
                if (scanned == null) message.value = if (queued == null) "source_selected" else "queued"
                if (queued != null) start(app, queued.id, replace = true)
                if (done != null) withContext(Dispatchers.Main.immediate) { done(key) }
            }
        }
    }

    internal fun selectProjectSource(source: Source, done: () -> Unit = {}) = action {
        sourceSwitch.withLock {
            val current = dao.source(source.key) ?: throw Problem("invalid")
            val pkg = current.updatePackage() ?: throw Problem("package")
            val local = installed(app, pkg)
            if (current.pkg != pkg || current.signer.isEmpty()) throw Problem("signer")
            val preferred = preferredSources(prefs.first())[pkg]
            val previousSigner = preferred?.let { dao.source(it) }?.signer.orEmpty()
            val catalogSigner = if (previousSigner.isEmpty() && preferred?.startsWith("$FDROID_REPO_KIND|") == true) {
                val previous = dao.source(preferred)?.indexFile()
                if (previous != null && !matchesSigner(previous.signers, current.signer)) throw Problem("signer")
                ""
            } else previousSigner
            val reference = local?.signer ?: catalogSigner
            if (reference.isNotEmpty() && current.signer != reference) throw Problem("signer")
            rememberSource(app, pkg, current.key)
            message.value = "source_selected"
            withContext(Dispatchers.Main.immediate) { done() }
        }
    }

    fun subscribe(key: String, release: Release?) = action {
        saveSubscription(key, release)
        message.value = "saved"
    }

    private suspend fun saveSubscription(key: String, release: Release?, newOnly: Boolean = false) {
        sourceSwitch.withLock {
            LibraryDb.open(app).withTransaction {
                val current = dao.source(key)
                if (newOnly && (current != null || dao.source(sourceKey("GitHub", key.address(), true)) != null))
                    throw Problem("busy")
                val policy = prefs.first().policyFor(key, current)
                dao.add(listOf(Source(key)))
                if (current == null) app.settings.edit { it[prereleaseKey(key)] = policy.name }
                dao.saveSelection(key, release?.takeIf { it.matchesPolicy(policy) })
            }
        }
    }

    internal suspend fun subscribeScanned(
        selected: List<ScanRow>, report: (ScanRow, String?) -> Unit
    ) = withContext(Dispatchers.IO) {
        val wanted = selected.mapNotNull { it.candidate?.pkg }.toSet()
        val catalogs = mutableMapOf<FdroidRepo, Result<ScanCatalog>>()
        for (row in selected) {
            ensureActive()
            val error = try {
                require(row.selectable)
                val candidate = row.candidate
                if (candidate == null) {
                    val key = validateKey(requireNotNull(row.key))
                    require(key.startsWith("GitHub|0|"))
                    // A name guess cannot establish a package, APK variant or signer binding.
                    withContext(NonCancellable) { saveSubscription(key, null, newOnly = true) }
                } else {
                    val catalog = catalogs.getOrPut(candidate.repo) {
                        runCatching { FdroidCatalog.cachedForScan(app, candidate.repo, wanted) ?: throw Problem("repo_app") }
                    }.getOrThrow()
                    val entry = catalog.entries[candidate.pkg] ?: throw Problem("repo_app")
                    ensureActive()
                    // Finish both Room and the preferred-source write before honoring cancellation.
                    withContext(NonCancellable) { selectFdroidEntry(entry, null, false, null, row) }
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.reason()
            }
            withContext(NonCancellable + Dispatchers.Main.immediate) { report(row, error) }
        }
    }

    fun remove(source: Source) = action {
        val rows = sourceSwitch.withLock {
            LibraryDb.open(app).withTransaction {
                val tasks = dao.tasks().filter { it.source == source.key }
                tasks.forEach { dao.deleteTask(it.id) }
                dao.remove(source.key)
                dao.clearHistory(source.key)
                app.settings.edit { it.remove(prereleaseKey(source.key)) }
                versions.forget(source.key)
                tasks
            }
        }
        rows.forEach { discard(app, it) }
    }

    fun ignore(source: Source, tag: String) = action { dao.ignore(source.key, tag) }
    fun onForeground() = action { startup.join(); foregroundChecks(app) }

    fun unlockSource(pkg: String, missing: String) = action {
        sourceSwitch.withLock {
            val key = stringPreferencesKey("update-source:$pkg")
            app.settings.edit { if (it[key] == missing) it.remove(key) }
            dispatchChecks(app, dao.sources().filter { it.updatePackage() == pkg }, "manual")
        }
    }

    fun check(rows: List<Source>, all: Boolean = false) = action {
        dispatchChecks(app, rows, "manual", all)
        message.value = "checking"
    }
    fun cancel(task: Transfer) = action { discard(app, task) }
    fun pause(task: Transfer) = action { dao.pause(task.id, now()) }
    fun retry(task: Transfer) = action {
        val source = dao.source(task.source) ?: throw Problem("package")
        if (!source.allowedUpdate(preferredSources(prefs.first()))) throw Problem("inactive_source")
        if (dao.retry(task.id, now())) start(app, task.id, replace = true) else message.value = "busy"
    }

    private suspend fun enqueue(source: Source, release: Release, asset: Asset, listed: Boolean = false): Boolean {
        val settings = prefs.first()
        val policy = settings.policy(source.key)
        if (asset !in release.files || !policy.visible(release.preview)) return false
        if (!listed && (!release.matchesPolicy(policy) || source.latest() != release)) return false
        if (!source.allowedUpdate(preferredSources(settings))) throw Problem("inactive_source")
        if (fdroidPackage(source.key) != null && !validSignedAsset(asset)) throw Problem("repo_update_first")
        if (!candidate(source, release)) return false
        if (source.pkg.isNotEmpty() && variant(asset.name, release.tag) != source.variant) return false
        val task = Transfer(source = source.key, tag = release.tag, file = asset.json().toString())
        if (listed) {
            if (!versions.contains(source, release, asset)) return false
            if (fdroidPackage(source.key) != null) {
                val entry = signedApp(app, source.key, cached = true)
                val verified = entry.versionList(source, installed(app, entry.packageName))
                if (verified.entries.none { it.release == release }) throw Problem("repo_changed")
            }
            if (!dao.enqueueListed(task, release)) return false
        } else if (!dao.enqueue(task)) return false
        start(app, task.id)
        return true
    }
    fun queue(source: Source, release: Release, asset: Asset, listed: Boolean = false) = action {
        val current = dao.source(source.key) ?: throw Problem("package")
        message.value = if (enqueue(current, release, asset, listed)) "queued" else "busy"
    }
    fun batch() = action {
        var count = 0
        val selected = preferredSources(prefs.first())
        for (source in dao.sources().filter { it.allowedUpdate(selected) }) {
            val release = source.latest() ?: continue
            if (source.pkg.isEmpty() || source.error.isNotEmpty()) continue
            val file = release.files.singleOrNull { variant(it.name, release.tag) == source.variant } ?: continue
            val local = installed(app, source.pkg)
            if (local != null && local.signer != source.signer) continue
            if (!release.matchesPolicy(prefs.first().policy(source.key)) ||
                source.knownDowngrade(release, local)) continue
            if (!needsDownload(source, release.tag, file, local)) continue
            if (enqueue(source, release, file)) count++
        }
        message.value = if (count > 0) "queued" else "none"
    }

    fun confirm(task: Transfer, activity: Activity?, privileged: Boolean = false, reinstall: Boolean = false) {
        if (!installing.compareAndSet(false, true)) return
        action {
            try {
                val source = dao.source(task.source) ?: throw Problem("package")
                if (!source.allowedUpdate(preferredSources(prefs.first()))) throw Problem("inactive_source")
                if (task.tag == source.ignored || task.state != "ready") throw Problem("ignored")
                val (info, _) = inspect(app, task, source)
                if (task.pkg != info.pkg || task.signer != info.signer || task.code != info.code) throw Problem("package")
                if (dao.task(task.id) == null) throw Problem("invalid")
                if (activity == null) {
                    if (dao.bind(source.key, info.pkg, info.signer, variant(task.asset().name, task.tag)) == 0) throw Problem("package")
                    dao.verified(source.key, task.file, task.tag, task.code)
                    message.value = "saved"
                } else {
                    if (source.pkg.isEmpty()) throw Problem("package")
                    val current = installed(app, info.pkg)
                    if (current != null && current.code > info.code) throw Problem("downgrade")
                    if (current != null && current.signer != info.signer) throw Problem("signer")
                    if (current?.code == info.code && !reinstall) throw Problem("current")
                    withContext(Dispatchers.Main) {
                        if (activity.isFinishing || activity.isDestroyed) return@withContext
                        val automaticInstall = privileged && !reinstall && prefs.first()[installer] != "system"
                        if (automaticInstall && shizukuStatus() == ShizukuStatus.Authorized) {
                            try {
                                privilegedInstall(app, task.apk(app))
                                return@withContext
                            } catch (e: Problem) {
                                if (e.reason != "service" && e.reason != "permission") throw e
                            } catch (_: SecurityException) {
                                // Permission was revoked between the check and the service call.
                            } catch (_: android.os.RemoteException) {
                                // Binder disconnected.
                            }
                        }
                        if (activity.isFinishing || activity.isDestroyed) return@withContext
                        if (automaticInstall) message.value = "fallback"
                        systemInstall(activity, task.apk(app))
                    }
                    epoch.update { it + 1 }
                }
            } finally { installing.value = false }
        }
    }

    private fun readVault() {
        val vault = Vault(app)
        vaultInfo.value = vault.get("github").isNotEmpty() to vault.get("dav").let {
            if (it.isEmpty()) "" else JSONObject(it).getString("url")
        }
    }
    fun token(value: String) = action {
        require(value.all { it.code in 33..126 })
        Vault(app).put("github", value)
        app.settings.edit { it.remove(blockedUntil); it.remove(quota); it.remove(resetAt) }
        readVault()
        message.value = "saved"
    }
    fun server(url: String, user: String, pass: String) = action {
        val data = if (url.isBlank()) "" else {
            require(secureUrl(url).rawQuery == null && ':' !in user)
            JSONObject().put("url", url).put("user", user).put("pass", pass).toString()
        }
        Vault(app).put("dav", data)
        readVault()
        message.value = "saved"
    }
    fun transfer(export: Boolean, uri: Uri? = null) = action {
        val data = if (export) backup(dao.sources(), prefs.first()) else null
        val result = if (uri == null) dav(app, data) else document(app, uri, data)
        if (result == null) message.value = "saved" else pending.value = restoreSubscriptions(result)
    }
    internal fun merge(rows: List<RestoredSource>) = action {
        sourceSwitch.withLock {
            LibraryDb.open(app).withTransaction {
                val additions = rows.filter { dao.source(it.key) == null }
                dao.add(additions.map { it.source })
                app.settings.edit { settings ->
                    for (row in additions) settings[prereleaseKey(row.key)] = row.policy.name
                }
            }
        }
        pending.value = null
        message.value = "saved"
    }
}

suspend fun translate(notes: String, chinese: Boolean): String {
    val options = TranslatorOptions.Builder()
        .setSourceLanguage(if (chinese) TranslateLanguage.ENGLISH else TranslateLanguage.CHINESE)
        .setTargetLanguage(if (chinese) TranslateLanguage.CHINESE else TranslateLanguage.ENGLISH).build()
    val client = Translation.getClient(options)
    try {
        client.downloadModelIfNeeded().await()
        return notes.chunked(3500).joinTranslated { client.translate(it).await() }
    } finally { client.close() }
}
private suspend fun List<String>.joinTranslated(block: suspend (String) -> String): String = buildString {
    for (text in this@joinTranslated) append(block(text))
}
