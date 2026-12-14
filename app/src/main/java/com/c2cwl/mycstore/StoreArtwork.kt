package com.c2cwl.mycstore

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal enum class ImageKind(val limit: Long) {
    Icon(1024L * 1024), Screenshot(5L * 1024 * 1024)
}

internal data class RepoImage(
    val repo: FdroidRepo, val path: String, val kind: ImageKind,
    val sha256: String? = null, val size: Long? = null, val updated: Long? = null, val legacyIcon: Boolean = false
) {
    val url get() = "${fdroidRepoUrl(repo.url)}/${imagePath(path)}"
}

internal data class Artwork(val icon: RepoImage? = null, val screenshots: List<RepoImage> = emptyList())

// Some repositories use padded URL-safe Base64 filenames. Keep APK path rules unchanged.
internal fun imagePath(raw: String): String {
    fdroidRelative(raw.replace('=', '_'))
    return raw.removePrefix("/")
}

internal fun localeKeys(translations: JSONObject, locale: Locale): List<String> {
    val keys = translations.keys().asSequence().sorted().toList()
    fun tag(key: String) = key.replace('_', '-').lowercase(Locale.ROOT)
    val language = tag(locale.language)
    val exact = tag(locale.toLanguageTag())
    return keys.sortedBy {
        val key = tag(it)
        when {
            key == exact -> 0
            key == language -> 1
            key.substringBefore('-') == language -> 2
            key == "en-us" -> 3
            key == "en" -> 4
            key.startsWith("en-") -> 5
            else -> 6
        }
    }
}

private val imageDigest = Regex("[0-9a-f]{64}")
private val localeDirectory = Regex("[a-zA-Z0-9_-]{1,64}")

internal fun fdroidArtwork(repo: FdroidRepo, pkg: String, metadata: JSONObject?, locale: Locale): Artwork {
    if (metadata == null) return Artwork()
    val updated = metadata.optLong("lastUpdated").takeIf { it > 0 }
    fun image(item: Any?, kind: ImageKind, directory: String? = null): RepoImage? {
        val file = item as? JSONObject
        val name = (file?.opt("name") ?: item) as? String ?: return null
        if (directory != null && ('/' in name || name.isBlank())) return null
        val raw = if (directory == null) name else "$directory/$name"
        val path = try { imagePath(raw) } catch (_: Problem) { return null }
        val hash = if (file != null && !file.isNull("sha256"))
            (file.opt("sha256") as? String)?.lowercase(Locale.ROOT)?.takeIf(imageDigest::matches) ?: return null
        else null
        val size = if (file != null && !file.isNull("size"))
            file.optLong("size").takeIf { it in 1..kind.limit } ?: return null
        else null
        return RepoImage(repo, path, kind, hash, size, if (hash == null) updated else null,
            legacyIcon = kind == ImageKind.Icon && directory != null)
    }
    val icons = metadata.optJSONObject("icon")
    val icon = if (icons != null) localeKeys(icons, locale).firstNotNullOfOrNull {
        image(icons.opt(it), ImageKind.Icon)
    } else image(metadata.opt("icon"), ImageKind.Icon, "icons-640")

    fun pictures(files: JSONArray?, directory: String? = null): List<RepoImage>? {
        if (files == null) return null
        return (0 until minOf(files.length(), 32)).mapNotNull {
            image(files.opt(it), ImageKind.Screenshot, directory)
        }.distinct().take(12).takeIf { it.isNotEmpty() }
    }
    val screens = metadata.optJSONObject("screenshots")
    for (device in listOf("phone", "sevenInch", "tenInch")) {
        val localized = screens?.optJSONObject(device) ?: continue
        val shots = localeKeys(localized, locale).firstNotNullOfOrNull { pictures(localized.optJSONArray(it)) }
        if (shots != null) return Artwork(icon, shots)
    }
    val legacy = metadata.optJSONObject("localized")
    val shots = legacy?.let { translations ->
        localeKeys(translations, locale).firstNotNullOfOrNull { key ->
            if (!localeDirectory.matches(key)) null else pictures(
                translations.optJSONObject(key)?.optJSONArray("phoneScreenshots"), "$pkg/$key/phoneScreenshots")
        }
    }
    return Artwork(icon, shots ?: pictures(metadata.optJSONArray("phoneScreenshots"), "$pkg/en-US/phoneScreenshots").orEmpty())
}

internal fun imageCacheKey(image: RepoImage): String = fdroidSha256(
    listOf(image.kind.name, image.repo.fingerprint, image.url, image.legacyIcon.toString(), image.sha256.orEmpty(),
        image.size?.toString().orEmpty(), image.updated?.toString().orEmpty()).joinToString("\u0000").toByteArray()
)

internal fun imageSample(width: Int, height: Int, edge: Int): Int? {
    if (width !in 1..16384 || height !in 1..16384 || width.toLong() * height > 64_000_000 || edge <= 0) return null
    var sample = 1
    while (maxOf(width, height) > edge * sample) sample *= 2
    return sample
}

internal fun avatarIndex(seed: String, count: Int) = Math.floorMod(seed.hashCode(), count)

internal fun avatarLetters(name: String): String {
    val letters = name.filter(Char::isLetterOrDigit)
    val capitals = letters.filter(Char::isUpperCase)
    return (if (capitals.length >= 2) capitals else letters).take(2).uppercase(Locale.ROOT).take(2).ifEmpty { "?" }
}
