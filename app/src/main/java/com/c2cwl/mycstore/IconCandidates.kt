package com.c2cwl.mycstore

import org.json.JSONObject
import java.net.URLEncoder

private val excludedModules = setOf("build", "test", "androidtest", "testfixtures")

internal fun manifestPath(paths: List<String>): String? = paths.asSequence()
    .filter { it.substringAfterLast('/') == "AndroidManifest.xml" }
    .filterNot { path -> path.lowercase().split('/').any { it in excludedModules || it == "." || it == ".." ||
        it.isEmpty() || '\\' in it } }
    .minWithOrNull(compareBy<String> {
        when (it) {
            "app/src/main/AndroidManifest.xml" -> 0
            "android/app/src/main/AndroidManifest.xml" -> 1
            else -> 2
        }
    }.thenBy { path -> path.removeSuffix("src/main/AndroidManifest.xml").count { it == '/' } }
        .thenBy { !it.endsWith("src/main/AndroidManifest.xml") }.thenBy { it })

// Only inspect the opening application tag. Never resolve XML entities or external resources.
private val comments = Regex("""(?s)<!--.*?-->""")
private val applicationTag = Regex("""<application(?=\s)[^>]*>""")
private val iconAttribute = Regex("""\sandroid:icon\s*=\s*["']@(?:mipmap|drawable)/([A-Za-z0-9_]+)["']""")

internal fun declaredIcon(xml: String): String? {
    val tag = applicationTag.find(comments.replace(xml, "")) ?: return null
    return iconAttribute.find(tag.value)?.groupValues?.get(1)?.lowercase()
}

private data class Candidate(val path: String, val stem: String, val variant: Int, val density: Int, val locale: Int = 0)

private val densities = listOf("ldpi", "mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
private val exclusions = listOf("background", "monochrome", "notification", "splash", "banner", "feature",
    "badge", "store", "source")
private val prefixes = listOf("ic_launcher", "icon", "appicon", "app_icon")
private val foregrounds = listOf("_foreground", "_fore", "_fg")

private fun candidateIcon(path: String, declared: String?): Candidate? {
    val parts = path.lowercase().split('/')
    if (parts.size < 2 || parts.any { it.isEmpty() || it == "." || it == ".." || '\\' in it }) return null
    val folder = parts[parts.lastIndex - 1]
    val file = parts.last()
    val stem = file.substringBeforeLast('.')
    val ext = file.substringAfterLast('.', "")
    if (stem == "icon" && folder == "images" && "metadata" in parts && ext in listOf("png", "webp", "jpg")) {
        val locale = when (parts.getOrNull(parts.size - 3)?.replace('_', '-')) {
            "en-us" -> 2
            "en" -> 1
            else -> 0
        }
        return Candidate(path, "metadata/icon", 4, 5, locale)
    }
    if (ext != "png" && ext != "webp" || !folder.startsWith("mipmap") && !folder.startsWith("drawable")) return null
    val variant = when {
        stem == declared -> 5
        exclusions.any { it in stem } || stem.endsWith("_back") || stem.endsWith("_bg") -> return null
        "launcher" !in stem && prefixes.none { stem.startsWith(it) } -> return null
        foregrounds.any { stem.endsWith(it) } -> 2
        stem.endsWith("_round") -> 3
        else -> 4
    }
    val density = folder.split('-').maxOf { densities.indexOf(it) + 1 }
    return Candidate(path, stem, variant, density)
}

internal fun rankIconPaths(paths: List<String>, declared: String?): List<String> =
    paths.mapNotNull { candidateIcon(it, declared) }
        .sortedWith(compareByDescending<Candidate> { it.variant }.thenByDescending { it.density }
            .thenBy { it.stem == "metadata/icon" }.thenByDescending { it.locale }.thenBy { it.path })
        .distinctBy { it.stem }.take(12).map { it.path }

internal data class IconProject(val host: String, val path: String) {
    val github get() = host == "github.com"
    val gitlab get() = host == "gitlab.com"
    val avatar get() = if (github) "https://github.com/${path.substringBefore('/')}.png" else null

    fun treeUrl(page: Int) = when {
        github -> "https://api.github.com/repos/$path/git/trees/HEAD?recursive=1"
        gitlab -> "https://$host/api/v4/projects/${path.replace("/", "%2F")}/repository/tree?recursive=true&ref=HEAD&per_page=100&page=$page"
        else -> "https://$host/api/v1/repos/$path/git/trees/HEAD?recursive=true&per_page=1000&page=$page"
    }

    fun rawUrl(file: String): String {
        val encoded = file.split('/').joinToString("/") {
            require(it.isNotEmpty() && it != "." && it != ".." && '\\' !in it)
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        return when {
            github -> "https://raw.githubusercontent.com/$path/HEAD/$encoded"
            gitlab -> "https://$host/$path/-/raw/HEAD/$encoded"
            else -> "https://$host/$path/raw/HEAD/$encoded"
        }
    }
}

internal fun iconProject(key: String): IconProject? {
    val host = when (key.substringBefore('|')) {
        "GitHub" -> "github.com"
        "GitLab" -> "gitlab.com"
        "Codeberg" -> "codeberg.org"
        else -> return null
    }
    return IconProject(host, validateKey(key).address())
}

internal data class IconHints(val image: String?, val project: IconProject?)

private fun linkedProject(link: String): IconProject? {
    val uri = secureUrl(link)
    val host = uri.host.lowercase()
    val path = uri.rawPath.removePrefix("/").trimEnd('/')
    if (host == "api.github.com" && path.startsWith("repos/")) {
        return iconProject(sourceKey("GitHub", path.removePrefix("repos/").split('/').take(2).joinToString("/"), false))
    }
    val project = when (host) {
        "gitlab.com" -> path.substringBefore("/-/")
        "github.com", "raw.githubusercontent.com", "codeberg.org", "gitea.com" ->
            path.split('/').take(2).joinToString("/")
        else -> return null
    }.removeSuffix(".git")
    val kind = when (host) {
        "gitlab.com" -> "GitLab"
        "github.com", "raw.githubusercontent.com" -> "GitHub"
        else -> "Codeberg"
    }
    val result = iconProject(sourceKey(kind, project, false)) ?: return null
    return if (host == "gitea.com") result.copy(host = host) else result
}

internal fun jsonIconHints(address: String, data: JSONObject): IconHints {
    val base = secureUrl(address)
    fun fields(vararg keys: String) = keys.asSequence().mapNotNull { (data.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }
    val image = fields("icon", "iconUrl", "icon_url").firstNotNullOfOrNull {
        runCatching {
            val url = secureUrl(base.resolve(it).toString())
            require(url.host.equals(base.host, true) || url.host.lowercase() in setOf("github.com", "raw.githubusercontent.com",
                "gitlab.com", "codeberg.org", "gitea.com"))
            url.toString()
        }.getOrNull()
    }
    val links = fields("repository", "repo", "repositoryUrl", "repository_url", "repoUrl", "repo_url",
        "homepage", "homePage", "website") + sequenceOf(address)
    return IconHints(image, links.firstNotNullOfOrNull { runCatching { linkedProject(it) }.getOrNull() })
}
