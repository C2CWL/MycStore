package com.c2cwl.mycstore

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class VersionEntry(
    val release: Release,
    val published: Long? = null,
    val name: String = release.versionName ?: release.tag,
    val minSdk: Int? = null,
    val targetSdk: Int? = null,
    val code: Long? = null
) {
    val version = if (code == null) tagVersion(name) else null

    fun fileFor(source: Source) = release.files.firstOrNull {
        source.pkg.isEmpty() || variant(it.name, release.tag) == source.variant
    }

    fun installedOn(local: Identity?): Boolean = local != null && when {
        code != null -> code == local.code
        local.name.isBlank() -> false
        else -> name == local.name || compareTags(name, local.name) == 0
    }
}

internal data class VersionList(
    val entries: List<VersionEntry>,
    val app: FdroidApp? = null,
    val hasPreviews: Boolean = entries.any { it.release.preview }
) {
    fun recommended(policy: PrereleasePolicy, local: Identity?, source: Source): VersionEntry? {
        val candidates = entries.filter {
            policy.accepts(it.release.preview, hasPreviews) && it.fileFor(source) != null &&
                !source.knownDowngrade(it.release, local)
        }
        // Signed catalogues use the Android versionCode. Project lists are newest first,
        // which breaks ties and supplies a fallback when no tags can be compared.
        if (app != null) return candidates.maxByOrNull { it.code ?: 0L }
        return candidates.maxWithOrNull(compareBy<VersionEntry> { it.version }.thenBy { it.published })
    }
}

internal fun formatReleaseTime(epochMs: Long, zone: ZoneId, dateOnly: Boolean): String =
    Instant.ofEpochMilli(epochMs).atZone(zone).format(
        DateTimeFormatter.ofPattern(if (dateOnly) "yyyy/MM/dd" else "yyyy/MM/dd HH:mm", Locale.ROOT)
    )

internal fun androidVersion(api: Int): String = when (api) {
    16 -> "4.1"
    17 -> "4.2"
    18 -> "4.3"
    19, 20 -> "4.4"
    21 -> "5.0"
    22 -> "5.1"
    23 -> "6.0"
    24 -> "7.0"
    25 -> "7.1"
    26 -> "8.0"
    27 -> "8.1"
    28 -> "9"
    29 -> "10"
    30 -> "11"
    31 -> "12"
    32 -> "12L"
    33 -> "13"
    34 -> "14"
    35 -> "15"
    36 -> "16"
    else -> "API $api"
}
