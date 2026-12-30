package com.sahl.hub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Automatically discovers public, non-fork, non-archived `Sahl*` repositories owned by
 * `AliSherif1309` via GitHub API with `If-None-Match` ETag caching (`304 Not Modified` = 0 quota).
 *
 * Auto-discovered apps are merged cleanly with curated `catalog.json` entries (never duplicating
 * existing repos) and are only surfaced in the UI once a published release with an `.apk` asset
 * exists. Every install still strictly enforces the pinned `CN=Sahl Apps` signing certificate.
 */
object GitHubRepoDiscovery {

    const val OWNER = "AliSherif1309"
    const val ENDPOINT = "https://api.github.com/users/$OWNER/repos?per_page=100&type=owner"

    private const val CACHE_FILE = "discovered_repos_v1.json"
    private const val PREF_ETAG = "repo_discovery_etag"
    private const val MAX_BYTES = 1024 * 1024

    data class HttpResult(
        val code: Int,
        val body: String = "",
        val etag: String? = null,
    )

    data class SyncResult(
        val repos: List<DiscoveredRepo>,
        val fromNotModified: Boolean = false,
        val newEtag: String? = null,
    )

    fun loadCached(context: Context): List<DiscoveredRepo> {
        val file = File(context.filesDir, CACHE_FILE)
        if (!file.isFile) return emptyList()
        return runCatching { parseCachedJson(file.readText(Charsets.UTF_8)) }.getOrElse { emptyList() }
    }

    fun clearCache(context: Context) {
        File(context.filesDir, CACHE_FILE).delete()
        SahlUi.prefs(context).edit().remove(PREF_ETAG).apply()
    }

    fun syncDiscoveredRepos(context: Context): SyncResult {
        val cached = loadCached(context)
        val prefs = SahlUi.prefs(context)
        val savedEtag = prefs.getString(PREF_ETAG, null)
        val token = SahlUi.githubToken(context).takeIf { it.isNotBlank() }

        val result = syncWithTransport(
            cached = cached,
            savedEtag = savedEtag,
        ) { etag ->
            val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "SahlHub-Android/${BuildConfig.VERSION_NAME}")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                if (!etag.isNullOrBlank()) {
                    setRequestProperty("If-None-Match", etag)
                }
            }
            try {
                val code = conn.responseCode
                val body = if (code == HttpURLConnection.HTTP_OK) readBounded(conn, MAX_BYTES) else ""
                HttpResult(code = code, body = body, etag = conn.getHeaderField("ETag"))
            } finally {
                conn.disconnect()
            }
        }

        if (!result.fromNotModified && result.repos.isNotEmpty()) {
            val tmp = File(context.filesDir, "$CACHE_FILE.tmp")
            val dst = File(context.filesDir, CACHE_FILE)
            runCatching {
                tmp.writeText(serializeCachedJson(result.repos), Charsets.UTF_8)
                if (!tmp.renameTo(dst)) {
                    tmp.copyTo(dst, overwrite = true)
                }
            }
            if (tmp.exists()) tmp.delete()
            if (!result.newEtag.isNullOrBlank()) {
                prefs.edit().putString(PREF_ETAG, result.newEtag).apply()
            }
        }
        return result
    }

    internal fun syncWithTransport(
        cached: List<DiscoveredRepo>,
        savedEtag: String?,
        request: (etag: String?) -> HttpResult,
    ): SyncResult {
        return runCatching {
            val resp = request(savedEtag)
            when (resp.code) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> SyncResult(
                    repos = cached,
                    fromNotModified = true,
                    newEtag = savedEtag,
                )
                HttpURLConnection.HTTP_OK -> SyncResult(
                    repos = parseSahlReposJson(resp.body),
                    fromNotModified = false,
                    newEtag = resp.etag ?: savedEtag,
                )
                else -> SyncResult(repos = cached, fromNotModified = false, newEtag = savedEtag)
            }
        }.getOrElse {
            SyncResult(repos = cached, fromNotModified = false, newEtag = savedEtag)
        }
    }

    /**
     * Parses GitHub `/users/AliSherif1309/repos` JSON array and keeps only public, non-fork,
     * non-archived repositories whose name starts with `Sahl`.
     */
    internal fun parseSahlReposJson(json: String): List<DiscoveredRepo> {
        val arr = JSONArray(json)
        val out = ArrayList<DiscoveredRepo>()
        val seen = HashSet<String>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val fullName = o.optString("full_name").trim()
            if (name.length <= 4 || !name.startsWith("Sahl")) continue
            if (!fullName.startsWith("$OWNER/", ignoreCase = true)) continue
            if (o.optBoolean("private", false)) continue
            if (o.optBoolean("fork", false)) continue
            if (o.optBoolean("archived", false)) continue
            if (!seen.add(fullName.lowercase())) continue

            val rawDesc = if (o.isNull("description")) "" else o.optString("description").trim()
            val htmlUrl = o.optString("html_url").trim().ifEmpty { "https://github.com/$fullName" }
            out.add(
                DiscoveredRepo(
                    name = name,
                    fullName = fullName,
                    description = rawDesc,
                    htmlUrl = htmlUrl,
                )
            )
        }
        return out
    }

    /**
     * Merges auto-discovered GitHub `Sahl*` repos with curated `catalog.json` entries without
     * duplicating any repo or package ID. Curated entries retain their EN/AR names & categories.
     */
    internal fun mergeWithCatalog(
        curated: List<CatalogApp>,
        discovered: List<DiscoveredRepo>,
        unionInstalledBySuffix: Map<String, String> = emptyMap(),
    ): List<CatalogApp> {
        val result = ArrayList<CatalogApp>(curated.size + discovered.size)
        val knownRepos = HashSet<String>(curated.size * 2)
        val knownPackages = HashSet<String>(curated.size * 2)

        for (app in curated) {
            result.add(app)
            knownRepos.add(app.repo.lowercase())
            knownPackages.add(app.packageName.lowercase())
        }

        for (repo in discovered) {
            if (knownRepos.contains(repo.fullName.lowercase())) continue

            val suffix = repo.name.removePrefix("Sahl")
                .replace(Regex("[^A-Za-z0-9]"), "")
                .lowercase()
            if (suffix.isEmpty()) continue

            val matchedPkg = unionInstalledBySuffix[suffix]
                ?: unionInstalledBySuffix["sahl$suffix"]
                ?: "com.sahl.$suffix"
            if (knownPackages.contains(matchedPkg.lowercase())) continue

            val displayName = formatRepoDisplayName(repo.name)
            val id = "auto_sahl_$suffix"
            val summary = repo.description.ifBlank { "Sahl Suite application ($displayName)" }

            result.add(
                CatalogApp(
                    id = id,
                    packageName = matchedPkg,
                    repo = repo.fullName,
                    nameEn = displayName,
                    nameAr = displayName,
                    summaryEn = summary,
                    summaryAr = summary,
                    category = "system",
                    accent = "#0B5D4B",
                    autoDiscovered = true,
                )
            )
            knownRepos.add(repo.fullName.lowercase())
            knownPackages.add(matchedPkg.lowercase())
        }

        return result
    }

    internal fun formatRepoDisplayName(repoName: String): String {
        val clean = repoName.replace('-', ' ').replace('_', ' ').trim()
        if (clean.startsWith("Sahl") && clean.length > 4 && clean[4] != ' ') {
            return "Sahl " + clean.substring(4)
        }
        return clean
    }

    private fun serializeCachedJson(repos: List<DiscoveredRepo>): String {
        val arr = JSONArray()
        for (r in repos) {
            arr.put(JSONObject().apply {
                put("name", r.name)
                put("fullName", r.fullName)
                put("description", r.description)
                put("htmlUrl", r.htmlUrl)
            })
        }
        return arr.toString()
    }

    private fun parseCachedJson(json: String): List<DiscoveredRepo> {
        val arr = JSONArray(json)
        val out = ArrayList<DiscoveredRepo>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val fullName = o.optString("fullName").trim()
            if (name.isEmpty() || fullName.isEmpty()) continue
            out.add(
                DiscoveredRepo(
                    name = name,
                    fullName = fullName,
                    description = o.optString("description").trim(),
                    htmlUrl = o.optString("htmlUrl").trim(),
                )
            )
        }
        return out
    }

    private fun readBounded(conn: HttpURLConnection, limit: Int): String {
        val bytes = conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > limit) throw IOException("Repo discovery response too large")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        return String(bytes, Charsets.UTF_8)
    }
}
