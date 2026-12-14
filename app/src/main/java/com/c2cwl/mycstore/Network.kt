package com.c2cwl.mycstore

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Problem(val reason: String) : IOException(reason)
class Temporary(val reason: String, val waitMillis: Long = 0) : IOException(reason)
fun Exception.reason() = when (this) {
    is Problem -> if (reason.startsWith("json_")) "invalid" else reason
    is Temporary -> reason
    is IOException -> "network"
    else -> "invalid"
}

class Vault(context: Context) {
    private val prefs = context.getSharedPreferences("vault", 0)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey("myc.v1", null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("myc.v1", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    fun put(name: String, value: String) = synchronized(Vault::class.java) {
        val edit = prefs.edit()
        if (value.isEmpty()) edit.remove(name) else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(name.toByteArray())
            edit.putString(name, Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP))
        }
        if (!edit.commit()) throw Problem("vault")
    }
    fun get(name: String): String = synchronized(Vault::class.java) {
        val value = prefs.getString(name, null) ?: return ""
        try {
            val data = Base64.decode(value, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
            cipher.updateAAD(name.toByteArray())
            String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
        } catch (_: Exception) { throw Problem("vault") }
    }
}

fun secureUrl(value: String): URI {
    val uri = URI(value)
    require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
        uri.port in listOf(-1, 443) && uri.rawFragment == null && value.length <= 4096)
    return uri
}

fun retryable(e: Exception, attempt: Int) = e is IOException && e !is Problem && attempt < 5

class Network(private val context: Context) {
    suspend fun open(address: String, github: Boolean = false, binary: Boolean = false,
                     offset: Long = 0, validator: String = "", end: Long? = null): HttpURLConnection {
        var uri = secureUrl(address)
        if (github) {
            require(uri.host == "api.github.com" && uri.path.startsWith("/repos/"))
            val remaining = (context.settings.data.first()[blockedUntil] ?: 0L) - now()
            if (remaining > 0) throw Temporary("limit", remaining)
        }
        repeat(5) { hop ->
            val auth = github && hop == 0
            val conn = uri.toURL().openConnection() as HttpURLConnection
            var keep = false
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "MycStore-Android")
                conn.setRequestProperty("Accept", if (binary) "application/octet-stream" else "application/json")
                if (binary) conn.setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0 || end != null) {
                    conn.setRequestProperty("Range", "bytes=$offset-${end ?: ""}")
                    if (validator.isNotEmpty()) conn.setRequestProperty("If-Range", validator)
                }
                if (auth) {
                    val token = Vault(context).get("github")
                    if (token.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
                }
                val status = conn.responseCode
                if (binary && status == -1) throw Temporary("network")
                if (auth) {
                    val left = conn.getHeaderField("X-RateLimit-Remaining")?.toIntOrNull()
                    val reset = conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()?.times(1000) ?: 0L
                    val wait = conn.retryDelay()
                    val delay = maxOf(wait ?: 0L, if (left == 0 || status == 429 || status == 503) reset - now() else 0L)
                    val limited = left == 0 || status == 429 || wait != null || (status == 503 && delay > 0)
                    context.settings.edit {
                        if (left != null) { it[quota] = left.toString(); it[resetAt] = reset }
                        if (limited) it[blockedUntil] = maxOf(it[blockedUntil] ?: 0L, now() + delay.coerceAtLeast(60_000L))
                    }
                    if (limited && status in listOf(403, 429, 503)) throw Temporary("limit", delay.coerceAtLeast(60_000L))
                }
                when (status) {
                    200, 206, 416 -> {
                        if (status != 200 && (!binary || (offset == 0L && end == null))) throw Problem("range")
                        keep = true
                        return conn
                    }
                    301, 302, 303, 307, 308 -> {
                        val next = secureUrl(uri.resolve(conn.getHeaderField("Location") ?: throw Problem("redirect")).toString())
                        if (if (github) !allowedRedirect(next) else next.host != uri.host &&
                            !(uri.host == "gitlab.com" && next.host == "storage.googleapis.com")) throw Problem("redirect")
                        uri = next
                    }
                    429, 503 -> throw serverFailure(status, conn.retryDelay())
                    408, in 500..599 -> throw Temporary("network")
                    else -> throw Problem("HTTP $status")
                }
            } finally { if (!keep) conn.disconnect() }
        }
        throw Problem("redirect")
    }
}
