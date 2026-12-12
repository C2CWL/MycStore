package com.c2cwl.mycstore

import java.net.URI
import java.util.Locale

private val fdroidFingerprintPattern = Regex("[0-9A-F]{64}")

internal data class FdroidRepoInput(val name: String, val url: String, val fingerprint: String)

internal fun reviewFdroidRepo(name: String, address: String, fingerprint: String): FdroidRepoInput? {
    val trimmedName = name.trim()
    val trimmedUrl = address.trim()
    val pin = fingerprint.filterNot { it == ':' || it.isWhitespace() }.uppercase(Locale.ROOT)
    if (trimmedName.length !in 1..100 || trimmedName.any { it.isISOControl() } || trimmedUrl.length !in 1..2048 ||
        !fdroidFingerprintPattern.matches(pin)) return null
    val url = runCatching { URI(trimmedUrl) }.getOrNull() ?: return null
    if (url.scheme != "https" || url.host.isNullOrBlank() || url.rawUserInfo != null ||
        url.rawQuery != null || url.rawFragment != null) return null
    return FdroidRepoInput(trimmedName, trimmedUrl, pin)
}

internal fun fdroidSearchTerms(text: String) =
    text.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotEmpty)

internal fun matchesFdroidTerms(fields: List<String>, terms: List<String>): Boolean {
    if (terms.isEmpty()) return true
    val normalized = fields.map { it.lowercase(Locale.ROOT) }
    return terms.all { term -> normalized.any { term in it } }
}

internal fun fdroidPageCount(count: Int, pageSize: Int): Int =
    if (count == 0) 1 else (count - 1) / pageSize + 1
