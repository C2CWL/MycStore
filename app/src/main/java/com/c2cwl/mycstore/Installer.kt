package com.c2cwl.mycstore

import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process as AndroidProcess
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.system.exitProcess

fun systemInstall(context: Activity, file: File) {
    if (!context.packageManager.canRequestPackageInstalls()) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        throw Problem("permission")
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.apk", file)
    context.startActivity(Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    })
    // A launched Intent is not evidence of installation. Refresh package state on resume.
}

/** Shizuku user service: pass only an already checked read-only descriptor. */
class InstallerService : IInstaller.Stub() {
    override fun destroy(): Unit = exitProcess(0)
    override fun install(apk: ParcelFileDescriptor, length: Long, profile: Int): Boolean {
        require(length in 1..MAX_BYTES && profile >= 0)
        ParcelFileDescriptor.AutoCloseInputStream(apk).use { input ->
            val proc = ProcessBuilder("/system/bin/pm", "install", "--user", profile.toString(), "-r", "-S", length.toString(), "-")
                .redirectErrorStream(true).start()
            try {
                proc.outputStream.use { input.copyTo(it) }
                val response = proc.inputStream.bufferedReader().use { it.readText() }
                return proc.waitFor() == 0 && response.lineSequence().any { it.trim() == "Success" }
            } finally { proc.destroy() }
        }
    }
}

internal enum class ShizukuStatus { Offline, Unauthorized, Authorized }

internal fun shizukuStatus(): ShizukuStatus = try {
    when {
        !Shizuku.pingBinder() -> ShizukuStatus.Offline
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuStatus.Authorized
        else -> ShizukuStatus.Unauthorized
    }
} catch (_: RuntimeException) {
    ShizukuStatus.Offline
}

suspend fun privilegedInstall(context: Context, file: File) {
    if (shizukuStatus() != ShizukuStatus.Authorized) throw Problem("permission")
    val args = Shizuku.UserServiceArgs(ComponentName(context, InstallerService::class.java))
        .daemon(false).processNameSuffix("installer").version(1)
    val ready = CompletableDeferred<IInstaller>()
    val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            ready.complete(IInstaller.Stub.asInterface(binder))
        }
        override fun onServiceDisconnected(name: ComponentName) { ready.completeExceptionally(Problem("service")) }
    }
    try {
        try {
            Shizuku.bindUserService(args, conn)
        } catch (_: RuntimeException) {
            throw Problem("service")
        }
        val service = withTimeoutOrNull(15000) { ready.await() } ?: throw Problem("service")
        withContext(Dispatchers.IO) {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                if (!service.install(it, file.length(), AndroidProcess.myUid() / 100000)) throw Problem("install")
            }
        }
    } finally { runCatching { Shizuku.unbindUserService(args, conn, true) } }
}
