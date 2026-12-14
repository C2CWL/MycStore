package com.c2cwl.mycstore

internal enum class IconLayer { Installed, Archive, Index, Repository, Developer, Letters }

internal fun iconOrder(
    expected: List<String>, installedSigner: String?, indexed: Boolean, kind: String
): List<IconLayer> = buildList {
    val local = installedSigner != null && (expected.isEmpty() || matchesSigner(expected, installedSigner))
    if (local) add(IconLayer.Installed)
    add(IconLayer.Archive)
    if (indexed) add(IconLayer.Index)
    if (!local && !indexed && kind in listOf("GitHub", "GitLab", "Codeberg", "JSON")) {
        add(IconLayer.Repository)
        // A JSON link must also resolve to github.com before an avatar URL exists.
        if (kind == "GitHub" || kind == "JSON") add(IconLayer.Developer)
    }
    add(IconLayer.Letters)
}

private const val HOUR = 3_600_000L
internal data class IconRecord(
    val tag: String, val time: Long, val url: String?, val failures: Int = 0, val imageTime: Long = time
) {
    fun fresh(version: String, now: Long): Boolean {
        if (version.isNotEmpty() && tag.isNotEmpty() && version != tag) return false
        val ttl = if (failures == 0) 7 * 24 * HOUR else minOf(24L, 1L shl (failures - 1).coerceIn(0, 5)) * HOUR
        return now - time in 0 until ttl
    }
}

internal fun iconPauseUntil(status: Int, remaining: Int?, resetSeconds: Long?, retryAfter: String?, now: Long): Long {
    val wait = parseRetryAfter(retryAfter, now)
    if (status != 403 && status != 429 && remaining != 0 && wait == null) return 0
    val reset = resetSeconds?.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000) ?: 0
    return maxOf(reset, now + (wait ?: 0)).takeIf { it > now } ?: (now + HOUR)
}

internal inline fun <T : Any> tryIconCandidates(urls: List<String>, load: (String) -> T?): T? {
    for (url in urls.distinct().take(3)) load(url)?.let { return it }
    return null
}
