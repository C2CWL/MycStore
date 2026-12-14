package com.c2cwl.mycstore

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import java.util.concurrent.atomic.AtomicLong

internal val networkGeneration = AtomicLong()
internal val offlineStatus = MutableStateFlow<Boolean?>(null)

private fun ConnectivityManager.connection(): Pair<Network?, Boolean?> = try {
    val network = activeNetwork
    val caps = getNetworkCapabilities(network)
    network to when {
        network == null -> true
        caps == null -> null
        else -> !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
} catch (_: RuntimeException) { null to null }

internal fun Context.downloadOffline() =
    getSystemService(ConnectivityManager::class.java)?.connection()?.second

class DownloadApplication : Application() {
    internal var hadLibrary = false
        private set

    override fun onCreate() {
        super.onCreate()
        // Snapshot before watchTasks opens Room, even on a brand-new installation.
        hadLibrary = getDatabasePath("library.db").exists()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            records().watchTasks().map { tasks ->
                tasks.any { it.state in listOf("queued", "running", "retry") }
            }.distinctUntilChanged().collectLatest { active ->
                if (!active) {
                    offlineStatus.value = null
                    return@collectLatest
                }
                val manager = getSystemService(ConnectivityManager::class.java) ?: return@collectLatest
                var previous: Pair<Network?, Boolean?>? = null
                callbackFlow<Unit> {
                    val callback = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) { trySend(Unit) }
                        override fun onLost(network: Network) { trySend(Unit) }
                        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(Unit) }
                    }
                    try {
                        manager.registerDefaultNetworkCallback(callback)
                    } catch (_: RuntimeException) {
                        offlineStatus.value = null
                        close()
                        return@callbackFlow
                    }
                    trySend(Unit)
                    awaitClose { runCatching { manager.unregisterNetworkCallback(callback) } }
                }.conflate().collect {
                    val current = manager.connection()
                    offlineStatus.value = current.second
                    // Clear the delay on loss too, while CONNECTED prevents execution.
                    // This survives process death before the network returns.
                    if (current.second != null && current != previous) {
                        // A socket can time out after the replacement network is already up.
                        if (previous != null) networkGeneration.incrementAndGet()
                        try {
                            expediteDownloads(this@DownloadApplication)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* The original scheduled request remains. */ }
                    }
                    previous = current
                }
            }
        }
    }
}
