package com.sahl.hub

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Fetches GitHub Releases for each Sahl repository with:
 * 1. HTTP Conditional Requests (`If-None-Match` ETag) so unchanged repos cost 0 API quota.
 * 2. Zero-rate-limit HTML fallback via `/releases/latest` + `/releases/expanded_assets/<tag>`
 *    whenever the anonymous GitHub API (60 req/hr) is rate-limited.
 * 3. Smart APK selection supporting ABI splits (e.g. SahlPDF arm64-v8a) and multi-APK repos
 *    (e.g. SahlTV-Launcher `SahlTV.apk`).
 * 4. Automatic `SHA256SUMS.txt` / `SHA256SUMS` and release-body SHA-256 extraction.
 * 5. On-demand Release History loader for inspecting previous versions and verified rollbacks.
 * 6. Live GitHub API rate-limit telemetry (`X-RateLimit-Remaining` / `X-RateLimit-Limit`).
 */
object GitHubReleaseClient {

    private const val CACHE_FILE = "release_cache_v1.json"
    private const val MAX_JSON_BYTES = 1024 * 1024
    private const val MAX_SHA_BYTES = 64 * 1024
    private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val SHA_LINE_REGEX = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")
    private val BARE_SHA_REGEX = Regex("^([0-9a-fA-F]{64})$")
    private val BODY_SHA_REGEX = Regex("([0-9a-fA-F]{64})")
    private val EXPANDED_ASSET_HREF = Regex("href=\"(/[^\"\\s]+/releases/download/[^\"\\s]+)\"")

    private val cacheLock = Any()

    @Volatile
    var lastRateLimit: RateLimitInfo = RateLimitInfo()
        private set

    data class FetchOutcome(
        val release: ReleaseInfo?,
        val status: CheckStatus,
        val error: String? = null,
    )

    fun loadCachedReleases(context: Context): Map<String, ReleaseInfo> = synchronized(cacheLock) {
        val file = File(context.filesDir, CACHE_FILE)
        if (!file.isFile) return emptyMap()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val map = LinkedHashMap<String, ReleaseInfo>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val repo = keys.next()
                val o = root.optJSONObject(repo) ?: continue
                map[repo] = releaseFromJson(o)
            }
            map
        }.getOrElse { emptyMap() }
    }

    fun saveCachedReleases(context: Context, map: Map<String, ReleaseInfo>) = synchronized(cacheLock) {
        val tmp = File(context.filesDir, "$CACHE_FILE.tmp")
        val dst = File(context.filesDir, CACHE_FILE)
        runCatching {
            val root = JSONObject()
            for ((repo, info) in map) {
                root.put(repo, releaseToJson(info))
            }
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
            }
        }
        if (tmp.exists()) tmp.delete()
    }

    fun clearCache(context: Context) = synchronized(cacheLock) {
        File(context.filesDir, CACHE_FILE).delete()
    }

    internal fun isRateLimitActive(info: RateLimitInfo, nowEpochSec: Long): Boolean =
        info.limit > 0 && info.remaining == 0 && info.resetEpochSec > nowEpochSec

    fun fetchLatestRelease(
        context: Context,
        app: CatalogApp,
        cached: ReleaseInfo?,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    ): FetchOutcome {
        val token = SahlUi.githubToken(context).takeIf { it.isNotBlank() }
        val nowEpochSec = System.currentTimeMillis() / 1000L

        // 1. Primary path: GitHub REST API with ETag conditional request
        //    Skip immediately to zero-quota web fallback if the API quota is already exhausted.
        val skipApi = isRateLimitActive(lastRateLimit, nowEpochSec)
        val apiResult = if (skipApi) {
            Result.success<FetchOutcome?>(null)
        } else {
            runCatching {
                val url = "https://api.github.com/repos/${app.repo}/releases/latest"
                val conn = openConnection(url, accept = "application/vnd.github+json", token = token)
                if (!cached?.etag.isNullOrBlank()) {
                    conn.setRequestProperty("If-None-Match", cached!!.etag)
                }
                try {
                    val code = conn.responseCode
                    captureRateLimit(conn, usedFallback = false)
                    when (code) {
                        HttpURLConnection.HTTP_NOT_MODIFIED -> {
                            if (cached != null) {
                                return@runCatching FetchOutcome(
                                    release = cached.copy(fetchedAtMs = System.currentTimeMillis()),
                                    status = CheckStatus.OK,
                                )
                            }
                            null
                        }
                        HttpURLConnection.HTTP_NOT_FOUND -> {
                            return@runCatching FetchOutcome(null, CheckStatus.NO_RELEASE)
                        }
                        HttpURLConnection.HTTP_OK -> {
                            val body = readBounded(conn, MAX_JSON_BYTES)
                            val etag = conn.getHeaderField("ETag")
                            val parsed = parseReleaseApiJson(
                                repo = app.repo,
                                json = body,
                                apkMatch = app.apkMatch,
                                supportedAbis = supportedAbis,
                                etag = etag,
                            ) ?: return@runCatching FetchOutcome(null, CheckStatus.NO_RELEASE)

                            val withSha = populateExpectedSha256(parsed, token)
                            return@runCatching FetchOutcome(withSha, CheckStatus.OK)
                        }
                        403, 429 -> {
                            // Rate-limited: trigger zero-rate-limit web fallback below
                            null
                        }
                        else -> {
                            throw IOException("HTTP $code")
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }

        if (apiResult.isSuccess && apiResult.getOrNull() != null) {
            return apiResult.getOrThrow()!!
        }

        // 2. Fallback path: zero-rate-limit GitHub web redirect + expanded_assets HTML
        val webResult = runCatching {
            fetchViaWebFallback(app, supportedAbis)
        }
        if (webResult.isSuccess) {
            lastRateLimit = lastRateLimit.copy(usedWebFallback = true)
            val rel = webResult.getOrNull()
            return if (rel != null) {
                FetchOutcome(mergeWebFallbackWithCache(rel, cached), CheckStatus.OK)
            } else {
                FetchOutcome(null, CheckStatus.NO_RELEASE)
            }
        }

        // 3. If we have a cached release, preserve it rather than wiping status on transient failure
        val errMsg = webResult.exceptionOrNull()?.message
            ?: apiResult.exceptionOrNull()?.message
            ?: "Network error"
        return FetchOutcome(cached, if (cached != null) CheckStatus.OK else CheckStatus.ERROR, errMsg)
    }

    /**
     * Fetches up to [limit] recent published non-draft/non-prerelease versions for the Version History
     * sheet inside App Details. Does not consume extra quota unless the user explicitly taps History.
     */
    fun fetchReleaseHistory(
        context: Context,
        app: CatalogApp,
        limit: Int = 6,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    ): List<ReleaseInfo> {
        val token = SahlUi.githubToken(context).takeIf { it.isNotBlank() }
        val url = "https://api.github.com/repos/${app.repo}/releases?per_page=${limit.coerceIn(1, 15)}"
        return runCatching {
            val conn = openConnection(url, accept = "application/vnd.github+json", token = token)
            try {
                val code = conn.responseCode
                captureRateLimit(conn, usedFallback = false)
                if (code != HttpURLConnection.HTTP_OK) return@runCatching emptyList()
                val body = readBounded(conn, MAX_JSON_BYTES)
                parseReleaseListJson(
                    repo = app.repo,
                    json = body,
                    apkMatch = app.apkMatch,
                    supportedAbis = supportedAbis,
                ).take(limit)
            } finally {
                conn.disconnect()
            }
        }.getOrElse { emptyList() }
    }

    /**
     * Populates `expectedSha256` from the release's `SHA256SUMS` asset if not already present.
     * Useful before installing an older release picked from Version History.
     */
    fun ensureExpectedSha256(context: Context, release: ReleaseInfo): ReleaseInfo {
        if (!release.expectedSha256.isNullOrBlank() || release.sha256AssetUrl.isNullOrBlank()) {
            return release
        }
        val token = SahlUi.githubToken(context).takeIf { it.isNotBlank() }
        return populateExpectedSha256(release, token)
    }

    internal fun parseReleaseListJson(
        repo: String,
        json: String,
        apkMatch: String?,
        supportedAbis: List<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ReleaseInfo> {
        val arr = JSONArray(json)
        val list = ArrayList<ReleaseInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rel = parseReleaseObject(
                repo = repo,
                o = obj,
                apkMatch = apkMatch,
                supportedAbis = supportedAbis,
                etag = null,
                nowMs = nowMs,
            )
            if (rel != null) list.add(rel)
        }
        return list
    }

    internal fun parseReleaseApiJson(
        repo: String,
        json: String,
        apkMatch: String?,
        supportedAbis: List<String>,
        etag: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): ReleaseInfo? = parseReleaseObject(
        repo = repo,
        o = JSONObject(json),
        apkMatch = apkMatch,
        supportedAbis = supportedAbis,
        etag = etag,
        nowMs = nowMs,
    )

    private fun parseReleaseObject(
        repo: String,
        o: JSONObject,
        apkMatch: String?,
        supportedAbis: List<String>,
        etag: String?,
        nowMs: Long,
    ): ReleaseInfo? {
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val tag = o.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val releaseName = o.optString("name").trim().ifEmpty { tag }
        val notes = o.optString("body").trim()
        val publishedAt = o.optString("published_at").trim()
        val assetsArr = o.optJSONArray("assets") ?: JSONArray()

        val assets = ArrayList<ReleaseAsset>(assetsArr.length())
        for (i in 0 until assetsArr.length()) {
            val a = assetsArr.optJSONObject(i) ?: continue
            val name = a.optString("name").trim()
            val url = a.optString("browser_download_url").trim()
            val size = a.optLong("size", 0L)
            val state = a.optString("state", "uploaded")
            if (name.isNotEmpty() && state == "uploaded" && isValidAssetUrl(repo, url)) {
                assets.add(ReleaseAsset(name = name, downloadUrl = url, sizeBytes = size, state = state))
            }
        }

        val apk = selectBestApk(assets, apkMatch, supportedAbis) ?: return null
        val shaAsset = findSha256Asset(assets)
        val bodySha = extractShaFromBody(notes, apk.name)

        return ReleaseInfo(
            repo = repo,
            tagName = tag,
            releaseName = releaseName,
            apkName = apk.name,
            apkUrl = apk.downloadUrl,
            apkSizeBytes = apk.sizeBytes,
            sha256AssetName = shaAsset?.name,
            sha256AssetUrl = shaAsset?.downloadUrl,
            expectedSha256 = bodySha,
            releaseNotes = notes,
            publishedAt = publishedAt,
            pageUrl = "https://github.com/$repo/releases/tag/$tag",
            fetchedAtMs = nowMs,
            etag = etag,
        )
    }

    private fun captureRateLimit(conn: HttpURLConnection, usedFallback: Boolean) {
        val rem = conn.getHeaderField("X-RateLimit-Remaining")?.toIntOrNull()
        val lim = conn.getHeaderField("X-RateLimit-Limit")?.toIntOrNull()
        val rst = conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()
        if (rem != null && lim != null) {
            lastRateLimit = RateLimitInfo(
                remaining = rem,
                limit = lim,
                resetEpochSec = rst ?: 0L,
                usedWebFallback = usedFallback,
            )
        }
    }

    /**
     * Selects the best compatible APK asset:
     * 1. Exact or prefix match when [apkMatch] is configured (e.g. `SahlTV.apk` or `SahlSync-`).
     * 2. Device ABI-specific APK matching the highest-priority ABI in [supportedAbis].
     * 3. Universal APK (no ABI token in filename).
     * 4. First APK as final fallback.
     */
    internal fun selectBestApk(
        assets: List<ReleaseAsset>,
        apkMatch: String?,
        supportedAbis: List<String>,
    ): ReleaseAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return null

        val narrowed = if (!apkMatch.isNullOrBlank()) {
            apks.firstOrNull { it.name.equals(apkMatch, ignoreCase = true) }?.let { return it }
            apks.filter { it.name.startsWith(apkMatch, ignoreCase = true) }.ifEmpty { apks }
        } else {
            apks
        }

        // Check for ABI-split APKs matching device ABIs in priority order
        for (abi in supportedAbis) {
            val match = narrowed.firstOrNull { it.name.contains(abi, ignoreCase = true) }
            if (match != null) return match
        }

        // Otherwise pick the universal APK (does not contain any ABI tag)
        val universal = narrowed.firstOrNull { asset ->
            KNOWN_ABIS.none { abi -> asset.name.contains(abi, ignoreCase = true) }
        }
        return universal ?: narrowed.first()
    }

    internal fun findSha256Asset(assets: List<ReleaseAsset>): ReleaseAsset? {
        return assets.firstOrNull { a ->
            val n = a.name.lowercase()
            n == "sha256sums.txt" || n == "sha256sums" ||
                n.endsWith(".sha256") || n.endsWith(".sha256sum")
        }
    }

    /**
     * Parses GNU coreutils `sha256sum` output (`<64-hex>  <filename>`) and finds the digest
     * matching [apkFileName].
     */
    internal fun parseSha256Sums(content: String, apkFileName: String): String? {
        val targetBase = apkFileName.substringAfterLast('/').lowercase()
        val nonEmptyLines = ArrayList<String>()

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            nonEmptyLines.add(line)
            val m = SHA_LINE_REGEX.matchEntire(line) ?: continue
            val hash = m.groupValues[1].lowercase()
            val fileToken = m.groupValues[2].trim().removePrefix("./").substringAfterLast('/').lowercase()
            if (fileToken == targetBase) {
                return hash
            }
        }
        // Fallback for single-hash `.sha256` files containing only a bare 64-hex digest.
        if (nonEmptyLines.size == 1) {
            val bare = BARE_SHA_REGEX.matchEntire(nonEmptyLines[0])
            if (bare != null) return bare.groupValues[1].lowercase()
        }
        return null
    }

    /**
     * Preserves cached release metadata (notes, size, publishedAt, ETag, checksum) when the
     * zero-quota HTML web fallback resolves the exact same tag.
     */
    internal fun mergeWebFallbackWithCache(fallback: ReleaseInfo, cached: ReleaseInfo?): ReleaseInfo {
        if (cached == null || !cached.tagName.equals(fallback.tagName, ignoreCase = true)) {
            return fallback
        }
        return fallback.copy(
            releaseName = fallback.releaseName.takeIf { it.isNotBlank() && it != fallback.tagName } ?: cached.releaseName,
            apkSizeBytes = if (fallback.apkSizeBytes > 0L) fallback.apkSizeBytes else cached.apkSizeBytes,
            expectedSha256 = fallback.expectedSha256 ?: cached.expectedSha256,
            releaseNotes = fallback.releaseNotes.ifBlank { cached.releaseNotes },
            publishedAt = fallback.publishedAt.ifBlank { cached.publishedAt },
            etag = fallback.etag ?: cached.etag,
        )
    }

    /**
     * Extracts a SHA-256 digest printed in the release body markdown (e.g.
     * `**SHA-256 (`SahlAdhan-v1.82.apk`):** `c198b5...``).
     *
     * Prefers a line referencing [apkFileName] directly so multi-APK releases never pick another
     * APK's digest. Only falls back to a generic SHA-256 line when no other `.apk` is named on it.
     */
    internal fun extractShaFromBody(body: String, apkFileName: String): String? {
        if (body.isBlank()) return null
        val lowerApk = apkFileName.lowercase()
        val lines = body.lineSequence().toList()

        // Pass 1: exact APK filename match on the same line
        for (line in lines) {
            if (line.lowercase().contains(lowerApk)) {
                val match = BODY_SHA_REGEX.find(line)
                if (match != null) return match.groupValues[1].lowercase()
            }
        }

        // Pass 2: generic SHA-256 line only if it does not refer to a different .apk file
        for (line in lines) {
            val lower = line.lowercase()
            val mentionsSha = lower.contains("sha-256") || lower.contains("sha256")
            if (mentionsSha && !lower.contains(".apk")) {
                val match = BODY_SHA_REGEX.find(line)
                if (match != null) return match.groupValues[1].lowercase()
            }
        }
        return null
    }

    internal fun isValidAssetUrl(repo: String, url: String): Boolean = try {
        val u = URI(url)
        val rawPathLower = u.rawPath.lowercase()
        u.scheme == "https" &&
            u.host.equals("github.com", ignoreCase = true) &&
            u.port == -1 &&
            u.userInfo == null &&
            u.query == null &&
            u.fragment == null &&
            u.rawPath.startsWith("/$repo/releases/download/", ignoreCase = true) &&
            !u.rawPath.contains('\\') &&
            !rawPathLower.contains("%2e") &&
            !rawPathLower.contains("%2f") &&
            !rawPathLower.contains("%5c") &&
            u.rawPath.split('/').none { it == "." || it == ".." }
    } catch (_: Exception) {
        false
    }

    private fun populateExpectedSha256(release: ReleaseInfo, token: String?): ReleaseInfo {
        val shaUrl = release.sha256AssetUrl ?: return release
        val shaText = runCatching { fetchTextWithRedirects(shaUrl, MAX_SHA_BYTES, token) }.getOrNull()
        val parsedSha = shaText?.let { parseSha256Sums(it, release.apkName) }
        return if (parsedSha != null) {
            release.copy(expectedSha256 = parsedSha)
        } else {
            release
        }
    }

    private fun fetchViaWebFallback(app: CatalogApp, supportedAbis: List<String>): ReleaseInfo? {
        val latestUrl = "https://github.com/${app.repo}/releases/latest"
        val conn = openConnection(latestUrl, accept = "text/html", token = null)
        val tag = try {
            val code = conn.responseCode
            val loc = when {
                code in 300..399 -> conn.getHeaderField("Location")?.let { rawLoc ->
                    runCatching { URI(latestUrl).resolve(rawLoc).toString() }.getOrDefault(rawLoc)
                }
                code == 200 -> conn.url?.toString()
                code == 404 -> return null
                else -> throw IOException("Web latest HTTP $code")
            } ?: return null
            val idx = loc.indexOf("/releases/tag/")
            if (idx < 0) return null
            loc.substring(idx + "/releases/tag/".length)
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore('/')
                .trim()
        } finally {
            conn.disconnect()
        }
        if (tag.isEmpty()) return null

        val expandedUrl = "https://github.com/${app.repo}/releases/expanded_assets/$tag"
        val html = fetchTextWithRedirects(expandedUrl, MAX_JSON_BYTES, token = null)
        val assets = parseExpandedAssetsHtml(app.repo, html)
        val apk = selectBestApk(assets, app.apkMatch, supportedAbis) ?: return null
        val shaAsset = findSha256Asset(assets)

        val base = ReleaseInfo(
            repo = app.repo,
            tagName = tag,
            releaseName = tag,
            apkName = apk.name,
            apkUrl = apk.downloadUrl,
            apkSizeBytes = 0L,
            sha256AssetName = shaAsset?.name,
            sha256AssetUrl = shaAsset?.downloadUrl,
            expectedSha256 = null,
            releaseNotes = "",
            publishedAt = "",
            pageUrl = "https://github.com/${app.repo}/releases/tag/$tag",
            fetchedAtMs = System.currentTimeMillis(),
            etag = null,
        )
        return populateExpectedSha256(base, token = null)
    }

    internal fun parseExpandedAssetsHtml(repo: String, html: String): List<ReleaseAsset> {
        val found = LinkedHashMap<String, ReleaseAsset>()
        for (m in EXPANDED_ASSET_HREF.findAll(html)) {
            val path = m.groupValues[1]
            val fullUrl = "https://github.com$path"
            if (!isValidAssetUrl(repo, fullUrl)) continue
            val name = path.substringAfterLast('/')
            if (name.isNotEmpty() && !found.containsKey(name)) {
                found[name] = ReleaseAsset(name = name, downloadUrl = fullUrl, sizeBytes = 0L)
            }
        }
        return found.values.toList()
    }

    internal fun isAllowedDownloadRedirect(url: String): Boolean = try {
        val u = URI(url)
        u.scheme == "https" &&
            u.port == -1 &&
            u.userInfo == null &&
            u.fragment == null &&
            (u.host.equals("github.com", ignoreCase = true) ||
                u.host.equals("release-assets.githubusercontent.com", ignoreCase = true) ||
                u.host.equals("objects.githubusercontent.com", ignoreCase = true))
    } catch (_: Exception) {
        false
    }

    private fun fetchTextWithRedirects(startUrl: String, maxBytes: Int, token: String?): String {
        var current = startUrl
        for (hop in 0..5) {
            val isGithubApiOrSite = URI(current).host.equals("github.com", ignoreCase = true)
            val conn = openConnection(current, accept = "*/*", token = if (isGithubApiOrSite) token else null)
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: run {
                    conn.disconnect()
                    throw IOException("Missing redirect location")
                }
                val next = URI(current).resolve(loc).toString()
                conn.disconnect()
                if (!isAllowedDownloadRedirect(next)) throw IOException("Blocked redirect host")
                current = next
            } else {
                try {
                    if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
                    return readBounded(conn, maxBytes)
                } finally {
                    conn.disconnect()
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun openConnection(url: String, accept: String, token: String?): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "SahlHub-Android/${BuildConfig.VERSION_NAME}")
            if (!token.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }

    private fun readBounded(conn: HttpURLConnection, limit: Int): String {
        val bytes = conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > limit) throw IOException("Response exceeds size limit")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun releaseToJson(r: ReleaseInfo): JSONObject = JSONObject().apply {
        put("repo", r.repo)
        put("tagName", r.tagName)
        put("releaseName", r.releaseName)
        put("apkName", r.apkName)
        put("apkUrl", r.apkUrl)
        put("apkSizeBytes", r.apkSizeBytes)
        put("sha256AssetName", r.sha256AssetName ?: JSONObject.NULL)
        put("sha256AssetUrl", r.sha256AssetUrl ?: JSONObject.NULL)
        put("expectedSha256", r.expectedSha256 ?: JSONObject.NULL)
        put("releaseNotes", r.releaseNotes)
        put("publishedAt", r.publishedAt)
        put("pageUrl", r.pageUrl)
        put("fetchedAtMs", r.fetchedAtMs)
        put("etag", r.etag ?: JSONObject.NULL)
    }

    private fun releaseFromJson(o: JSONObject): ReleaseInfo = ReleaseInfo(
        repo = o.getString("repo"),
        tagName = o.getString("tagName"),
        releaseName = o.optString("releaseName", o.getString("tagName")),
        apkName = o.getString("apkName"),
        apkUrl = o.getString("apkUrl"),
        apkSizeBytes = o.optLong("apkSizeBytes", 0L),
        sha256AssetName = o.optString("sha256AssetName").takeIf { it.isNotEmpty() && it != "null" },
        sha256AssetUrl = o.optString("sha256AssetUrl").takeIf { it.isNotEmpty() && it != "null" },
        expectedSha256 = o.optString("expectedSha256").takeIf { it.isNotEmpty() && it != "null" },
        releaseNotes = o.optString("releaseNotes", ""),
        publishedAt = o.optString("publishedAt", ""),
        pageUrl = o.optString("pageUrl", ""),
        fetchedAtMs = o.optLong("fetchedAtMs", 0L),
        etag = o.optString("etag").takeIf { it.isNotEmpty() && it != "null" },
    )
}
