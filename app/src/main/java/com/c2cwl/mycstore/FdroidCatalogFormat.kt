package com.c2cwl.mycstore

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.Reader
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.jar.JarFile
import java.util.zip.ZipFile

internal const val PROJECTION_VERSION = 3
private const val MAX_ENTRY_JSON = 256 * 1024
private const val MAX_PACKAGES = 12000
private const val MAX_INDEX_BYTES = 160L * 1024L * 1024L
private const val MAX_JSON_TOKEN_CHARS = 512 * 1024
private const val MAX_PROJECTED_CHARS = 24 * 1024 * 1024
private const val MAX_PROJECTED_NODES = 600000
private val digestPattern = Regex("[a-f0-9]{64}")
private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

internal data class FdroidIndexRef(val path: String, val sha256: String, val size: Long, val packages: Int)
internal data class FdroidSignedEntry(val timestamp: Long, val index: FdroidIndexRef, val diffs: Map<Long, FdroidIndexRef>)
internal data class FdroidCachedIndex(val timestamp: Long, val indexHash: String, val projection: JSONObject,
                                     val completeProjection: Boolean = true) {
    val reduced get() = projection.optInt("reduced") == 1

    fun snapshot(repo: FdroidRepo, locale: Locale = Locale.getDefault()): FdroidSnapshot {
        val packages = projection.getJSONObject("packages")
        val keys = packages.keys().asSequence()
        val all = keys.mapNotNull { packageName ->
            if (packageName.length > 255 || !packagePattern.matches(packageName)) return@mapNotNull null
            val app = packages.optJSONObject(packageName) ?: return@mapNotNull null
            val metadata = app.optJSONObject("metadata")
            val versions = app.optJSONObject("versions") ?: return@mapNotNull null
            val candidates = versions.keys().asSequence().mapNotNull {
                fdroidVersion(versions.optJSONObject(it) ?: return@mapNotNull null, it, locale)
            }.sortedWith(compareByDescending<FdroidVersion> { it.code }.thenBy { it.path }).toList()
            if (candidates.isEmpty()) return@mapNotNull null
            FdroidApp(repo, packageName, localized(metadata?.optJSONObject("name"), locale).ifBlank { packageName },
                localized(metadata?.optJSONObject("summary"), locale),
                metadata?.optJSONArray("categories").strings().distinct(), candidates,
                metadata?.opt("webSite") as? String, metadata?.opt("issueTracker") as? String,
                fdroidArtwork(repo, packageName, metadata, locale),
                metadata?.long("lastUpdated")?.takeIf { it > 0 } ?: candidates.mapNotNull { it.added }.maxOrNull(),
                (metadata?.opt("authorName") as? String)?.takeIf(String::isNotBlank))
        }.sortedWith(compareBy<FdroidApp> { it.name.lowercase(Locale.ROOT) }.thenBy { it.packageName }).toList()
        return FdroidSnapshot(timestamp, all)
    }
}

/** Verify the JAR signature on the exact entry.json bytes, not on metadata or an unverified key. */
internal fun readSignedFdroidEntry(file: File, fingerprint: String): FdroidSignedEntry {
    val pin = fdroidPin(fingerprint)
    try {
        JarFile(file, true, ZipFile.OPEN_READ).use { jar ->
            val entries = jar.entries().asSequence().toList()
            if (entries.size > 24 || entries.any { it.name.length > 160 } ||
                entries.map { it.name }.distinct().size != entries.size) throw Problem("invalid")
            val data = entries.filterNot { it.isDirectory || it.name.startsWith("META-INF/") }.singleOrNull()
                ?: throw Problem("invalid")
            if (data.name != "entry.json" || data.size !in 1L..MAX_ENTRY_JSON.toLong()) throw Problem("invalid")
            val bytes = jar.getInputStream(data).use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = stream.read(buffer)
                    if (n == -1) break
                    if (output.size() + n > MAX_ENTRY_JSON) throw Problem("size")
                    output.write(buffer, 0, n)
                }
                if (output.size().toLong() != data.size) throw Problem("size")
                output.toByteArray()
            }
            // Signers are set only after verifying the entire entry, including its digest.
            val signer = data.codeSigners?.singleOrNull()?.signerCertPath?.certificates?.firstOrNull() as? X509Certificate
                ?: throw Problem("signer")
            if (fdroidSha256(signer.encoded) != pin) throw Problem("signer")
            return parseSignedEntry(bytes)
        }
    } catch (e: SecurityException) { throw Problem("signer") }
}

private fun parseSignedEntry(bytes: ByteArray): FdroidSignedEntry {
    val root = projected(bytes.inputStream().reader(StandardCharsets.UTF_8), entryShape)
    val generation = root.long("timestamp")?.takeIf { it > 0L } ?: throw Problem("invalid")
    val signedFormat = root.long("version")?.takeIf { it > 0L } ?: throw Problem("invalid")
    // This parser supports index-v2 entries emitted by different fdroidserver releases.
    if (signedFormat > 999999L) throw Problem("invalid")
    val index = root.optJSONObject("index")?.let(::ref) ?: throw Problem("invalid")
    if (index.path != "index-v2.json") throw Problem("redirect")
    val diffs = root.optJSONObject("diffs") ?: JSONObject()
    val updates = diffs.keys().asSequence().associate { key ->
        val timestamp = key.toLongOrNull()?.takeIf { it > 0L && it < generation } ?: throw Problem("invalid")
        val artifact = diffs.optJSONObject(key)?.let(::ref) ?: throw Problem("invalid")
        if (artifact.path != "diff/$timestamp.json") throw Problem("redirect")
        timestamp to artifact
    }
    return FdroidSignedEntry(generation, index, updates)
}

private fun ref(item: JSONObject): FdroidIndexRef = FdroidIndexRef(
    fdroidRelative(item.opt("name") as? String ?: throw Problem("invalid")),
    normalizedDigest(item.opt("sha256")) ?: throw Problem("hash"),
    item.long("size")?.takeIf { it in 1..MAX_INDEX_BYTES } ?: throw Problem("size"),
    item.long("numPackages")?.takeIf { it in 0L..MAX_PACKAGES.toLong() }?.toInt() ?: throw Problem("invalid")
)

// Retry the same verified bytes with less optional metadata if they exceed the
// original projection budget. Never publish a partial delta or relax APK validation.
internal fun fullFdroidProjection(open: () -> Reader): JSONObject {
    for (shape in listOf(indexShape, iconsOnlyShape)) {
        try {
            val root = parseProjection(open(), false, shape)
            if (shape === iconsOnlyShape) root.put("reduced", 1)
            return root
        } catch (e: Problem) {
            if (e.reason != "size" && e.reason != "invalid") throw e
        }
    }
    return parseProjection(open(), false, coreShape).put("reduced", 1)
}

internal fun parseFdroidProjection(reader: Reader, diff: Boolean): JSONObject = parseProjection(reader, diff, indexShape)

private fun parseProjection(reader: Reader, diff: Boolean, shape: Fields): JSONObject {
    val root = projected(reader, shape)
    if (root.optJSONObject("repo")?.long("timestamp") == null) throw Problem("invalid")
    if (!root.has("packages") && diff) root.put("packages", JSONObject())
    if (root.optJSONObject("packages") == null) throw Problem("invalid")
    return root
}

internal fun validateFdroidProjection(root: JSONObject, generation: Long, packages: Int) {
    if (root.optJSONObject("repo")?.long("timestamp") != generation ||
        root.optJSONObject("packages")?.length() != packages) throw Problem("invalid")
}

internal fun applyFdroidDiff(old: JSONObject, diff: JSONObject, generation: Long, packages: Int): JSONObject {
    // JSON objects merge recursively; null removes a field, and other values replace whole fields.
    // Create fresh objects on touched paths so a failed delta never mutates trusted cached data.
    val candidate = merge(old, diff)
    // A delta and its base can individually fit while the merged cache does not.
    measureProjection(candidate, ProjectionBudget())
    validateFdroidProjection(candidate, generation, packages)
    return candidate
}

private fun merge(old: JSONObject, diff: JSONObject): JSONObject {
    val result = JSONObject()
    for (key in old.keys()) {
        if (!diff.has(key)) result.put(key, old.get(key))
    }
    for (key in diff.keys()) {
        val change = diff.get(key)
        if (change === JSONObject.NULL) continue
        val before = old.optJSONObject(key)
        result.put(key, if (change is JSONObject && before != null) merge(before, change) else change)
    }
    return result
}

internal fun parseFdroidCache(reader: Reader): FdroidCachedIndex {
    val root = projected(reader, cacheShape)
    val timestamp = root.long("timestamp")?.takeIf { it > 0L } ?: throw Problem("invalid")
    val hash = normalizedDigest(root.opt("indexHash")) ?: throw Problem("hash")
    val packages = root.optJSONObject("packages") ?: throw Problem("invalid")
    return FdroidCachedIndex(timestamp, hash,
        JSONObject().put("repo", JSONObject().put("timestamp", timestamp)).put("packages", packages)
            .also { if (root.optInt("reduced") == 1) it.put("reduced", 1) },
        completeProjection = root.long("projectionVersion") == PROJECTION_VERSION.toLong())
}

private fun fdroidVersion(value: JSONObject, key: String, locale: Locale): FdroidVersion? {
    val file = value.optJSONObject("file") ?: return null
    val name = file.opt("name") as? String ?: return null
    if (!name.endsWith(".apk", true)) return null
    val path = try { fdroidRelative(name) } catch (_: IOException) { return null }
    val hash = normalizedDigest(file.opt("sha256")) ?: return null
    if (normalizedDigest(key) != hash) return null
    val size = file.long("size")?.takeIf { it in 1..MAX_BYTES } ?: return null
    val manifest = value.optJSONObject("manifest") ?: return null
    val code = manifest.long("versionCode")?.takeIf { it > 0 } ?: return null
    val signers = manifest.optJSONObject("signer")?.optJSONArray("sha256").strings()
    val pins = signers.map { normalizedDigest(it) ?: return null }.distinct().sorted()
    if (pins.isEmpty()) return null
    val sdk = manifest.optJSONObject("usesSdk")
    val min = sdk?.long("minSdkVersion")?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: 0
    val max = listOfNotNull(manifest.long("maxSdkVersion"), sdk?.long("maxSdkVersion"))
        .filter { it in 1..Int.MAX_VALUE.toLong() }.minOrNull()?.toInt()
    if (max != null && max < min) return null
    return FdroidVersion((manifest.opt("versionName") as? String)?.takeIf { it.isNotBlank() } ?: code.toString(),
        code, size, hash, pins, path, min, max, manifest.optJSONArray("nativecode").strings().distinct(),
        localized(value.optJSONObject("whatsNew"), locale),
        sdk?.long("targetSdkVersion")?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt(),
        value.long("added")?.takeIf { it > 0 }, value.optJSONArray("releaseChannels")?.strings())
}

private fun localized(translations: JSONObject?, locale: Locale): String {
    if (translations == null) return ""
    return localeKeys(translations, locale).asSequence()
        .mapNotNull { translations.opt(it) as? String }.firstOrNull { it.isNotBlank() }.orEmpty()
}

private fun normalizedDigest(value: Any?): String? =
    (value as? String)?.lowercase(Locale.ROOT)?.takeIf(digestPattern::matches)

private fun JSONObject.long(name: String): Long? = when (val value = opt(name)) {
    is Long -> value
    is Int -> value.toLong()
    else -> null
}
private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else List(length()) { opt(it) as? String }.filterNotNull()

// Preserve only fields that can be presented or used for validation; ignore descriptions,
// permissions, and other large non-essential data before allocating them.
private sealed interface Shape
private data class Fields(val values: Map<String, Shape>) : Shape
private data class MapOf(val item: Shape, val max: Int) : Shape
private data class ArrayOf(val item: Shape, val max: Int) : Shape
private data class Text(val max: Int, val truncate: Boolean = false) : Shape
private data object Integer : Shape
private data class ImageObject(val shape: Shape) : Shape
private fun fields(vararg entries: Pair<String, Shape>) = Fields(mapOf(*entries))

private val fileShape = fields(
    "name" to Text(1025), "sha256" to Text(64), "size" to Integer
)
private val manifestShape = fields(
    "versionCode" to Integer, "versionName" to Text(256, true), "maxSdkVersion" to Integer,
    "nativecode" to ArrayOf(Text(32), 64), "signer" to fields("sha256" to ArrayOf(Text(64), 32)),
    "usesSdk" to fields("minSdkVersion" to Integer, "maxSdkVersion" to Integer, "targetSdkVersion" to Integer)
)
private val versionShape = fields("file" to fileShape, "manifest" to manifestShape,
    "added" to Integer, "releaseChannels" to ArrayOf(Text(64), 32),
    "whatsNew" to MapOf(Text(16000, true), 256))
private val screenshotsShape = MapOf(ArrayOf(ImageObject(fileShape), 128), 256)
private val legacyScreens = ArrayOf(Text(1025), 128)
private val metadataShape = fields(
    "name" to MapOf(Text(256, true), 256), "summary" to MapOf(Text(1024, true), 256),
    "webSite" to Text(1024), "issueTracker" to Text(1024),
    "authorName" to Text(256, true), "lastUpdated" to Integer,
    "icon" to ImageObject(MapOf(ImageObject(fileShape), 256)),
    "screenshots" to fields("phone" to screenshotsShape, "sevenInch" to screenshotsShape, "tenInch" to screenshotsShape),
    "localized" to MapOf(fields("phoneScreenshots" to legacyScreens), 256),
    "phoneScreenshots" to legacyScreens,
    "categories" to ArrayOf(Text(96, true), 128)
)
private fun packagesShape(metadata: Fields) = MapOf(fields(
    "metadata" to metadata, "versions" to MapOf(versionShape, 256)
), MAX_PACKAGES)
private fun indexFields(metadata: Fields) = fields("repo" to fields("timestamp" to Integer), "packages" to packagesShape(metadata))
private val indexShape = indexFields(metadataShape)
private val iconsOnly = Fields(metadataShape.values - setOf("screenshots", "localized", "phoneScreenshots"))
private val iconsOnlyShape = indexFields(iconsOnly)
private val coreShape = indexFields(Fields(iconsOnly.values - setOf("icon", "authorName", "lastUpdated")))
private val cacheShape = fields("projectionVersion" to Integer, "reduced" to Integer, "timestamp" to Integer,
    "indexHash" to Text(64), "packages" to packagesShape(metadataShape))
private val refShape = fields(
    "name" to Text(1025), "sha256" to Text(64), "size" to Integer, "numPackages" to Integer
)
private val entryShape = fields(
    "timestamp" to Integer, "version" to Integer, "index" to refShape, "diffs" to MapOf(refShape, 64)
)

private fun projected(reader: Reader, shape: Fields): JSONObject = try {
    JsonReader(TokenLimitedReader(reader)).use {
        val result = readValue(it, shape, ProjectionBudget()) as? JSONObject ?: throw Problem("invalid")
        if (it.peek() != JsonToken.END_DOCUMENT) throw Problem("invalid")
        result
    }
} catch (e: IOException) { throw e }
catch (_: Exception) { throw Problem("invalid") }

private class ProjectionBudget {
    private var chars = 0
    private var nodes = 0
    fun text(length: Int) {
        chars += length
        if (chars > MAX_PROJECTED_CHARS) throw Problem("size")
    }
    fun node() { if (++nodes > MAX_PROJECTED_NODES) throw Problem("size") }
}

private fun measureProjection(value: Any, budget: ProjectionBudget) {
    budget.node()
    when (value) {
        is JSONObject -> for (key in value.keys()) {
            budget.text(key.length)
            measureProjection(value.get(key), budget)
        }
        is JSONArray -> for (index in 0 until value.length()) measureProjection(value.get(index), budget)
        is String -> budget.text(value.length)
    }
}

/** Bound individual JSON tokens before JsonReader can allocate a large String for them. */
private class TokenLimitedReader(private val source: Reader) : Reader() {
    private var quoted = false
    private var escaped = false
    private var tokenLength = 0
    override fun read(cbuf: CharArray, off: Int, len: Int): Int {
        val count = source.read(cbuf, off, len)
        for (i in off until off + count) {
            val c = cbuf[i]
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') { quoted = false; tokenLength = 0; continue }
                if (++tokenLength > MAX_JSON_TOKEN_CHARS) throw Problem("size")
            } else {
                if (c == '"') { quoted = true; tokenLength = 0 }
                else if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == ',' || c == ':' ||
                    c == '[' || c == ']' || c == '{' || c == '}') tokenLength = 0
                else if (++tokenLength > 8192) throw Problem("size")
            }
        }
        return count
    }
    override fun close() = source.close()
}

private fun readValue(input: JsonReader, shape: Shape, budget: ProjectionBudget, countNode: Boolean = true): Any {
    if (countNode) budget.node()
    if (input.peek() == JsonToken.NULL) { input.nextNull(); return JSONObject.NULL }
    return when (shape) {
        is ImageObject -> when (input.peek()) {
            JsonToken.STRING -> readValue(input, Text(1025), budget, countNode = false)
            JsonToken.BEGIN_OBJECT -> readValue(input, shape.shape, budget, countNode = false)
            else -> { input.skipValue(); JSONObject.NULL }
        }
        is Fields -> {
            val result = JSONObject()
            input.beginObject()
            while (input.hasNext()) {
                val key = input.nextName()
                val type = shape.values[key]
                if (type == null) input.skipValue()
                else {
                    if (result.has(key)) throw Problem("invalid")
                    result.put(key, readValue(input, type, budget))
                }
            }
            input.endObject()
            result
        }
        is MapOf -> {
            val result = JSONObject()
            input.beginObject()
            while (input.hasNext()) {
                val key = input.nextName()
                if (result.length() >= shape.max || key.isEmpty() || key.length > 256 || result.has(key)) throw Problem("invalid")
                budget.text(key.length)
                result.put(key, readValue(input, shape.item, budget))
            }
            input.endObject()
            result
        }
        is ArrayOf -> {
            val result = JSONArray()
            input.beginArray()
            while (input.hasNext()) {
                if (result.length() >= shape.max) throw Problem("size")
                result.put(readValue(input, shape.item, budget))
            }
            input.endArray()
            result
        }
        is Text -> {
            if (input.peek() != JsonToken.STRING) throw Problem("invalid")
            val value = input.nextString()
            if (value.length > shape.max && !shape.truncate) throw Problem("size")
            budget.text(minOf(value.length, shape.max))
            value.take(shape.max).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        }
        Integer -> {
            if (input.peek() != JsonToken.NUMBER) throw Problem("invalid")
            input.nextString().toLongOrNull() ?: throw Problem("invalid")
        }
    }
}
