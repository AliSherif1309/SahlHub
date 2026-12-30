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
 * Hybrid catalog loader: ships with the bundled `assets/catalog.json` and optionally syncs
 * the latest `catalog.json` from `AliSherif1309/SahlHub` (main branch) so new Sahl apps appear
 * automatically without requiring a SahlHub APK update.
 *
 * Security: The trusted `CN=Sahl Apps` signing certificate SHA-256 fingerprint is pinned in code
 * and can never be weakened or replaced by a remote catalog file.
 */
object CatalogRepository {

    const val PINNED_SIGNING_CERT_SHA256 =
        "29749f664c0b22349814f710f6d856fb3d857b15b9e8a217cbfa4b74e66c79be"

    const val REMOTE_CATALOG_URL =
        "https://raw.githubusercontent.com/AliSherif1309/SahlHub/main/catalog.json"

    private const val CACHE_FILE = "catalog_cache.json"
    private const val PREF_ETAG = "catalog_etag"
    private const val MAX_CATALOG_BYTES = 512 * 1024
    private val VALID_REPO_REGEX = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
    private val VALID_PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

    fun loadLocal(context: Context): Catalog {
        val bundledJson = context.assets.open("catalog.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val bundled = parseCatalogJson(bundledJson, fromRemote = false)

        if (!SahlUi.remoteCatalogEnabled(context)) {
            return bundled
        }

        val cacheFile = File(context.filesDir, CACHE_FILE)
        if (cacheFile.isFile) {
            runCatching {
                val cached = parseCatalogJson(cacheFile.readText(Charsets.UTF_8), fromRemote = true)
                if (cached.apps.isNotEmpty()) {
                    return mergeCatalogs(bundled, cached)
                }
            }
        }
        return bundled
    }

    /**
     * Fetches remote `catalog.json` using ETag conditional GET (zero wasted bandwidth on 304).
     * Falls back seamlessly to local cache / bundled catalog on any error or offline state.
     */
    fun syncRemote(context: Context): Catalog {
        val local = loadLocal(context)
        if (!SahlUi.remoteCatalogEnabled(context)) return local

        val bundledJson = context.assets.open("catalog.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val bundled = parseCatalogJson(bundledJson, fromRemote = false)

        val prefs = SahlUi.prefs(context)
        val savedEtag = prefs.getString(PREF_ETAG, null)

        return runCatching {
            val conn = (URL(REMOTE_CATALOG_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "SahlHub-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/json")
                if (!savedEtag.isNullOrBlank()) {
                    setRequestProperty("If-None-Match", savedEtag)
                }
            }
            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    return@runCatching local
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    return@runCatching local
                }
                val body = readBounded(conn, MAX_CATALOG_BYTES)
                val remote = parseCatalogJson(body, fromRemote = true)
                if (remote.apps.isEmpty()) return@runCatching local

                val tmp = File(context.filesDir, "$CACHE_FILE.tmp")
                val dst = File(context.filesDir, CACHE_FILE)
                try {
                    tmp.writeText(body, Charsets.UTF_8)
                    if (!tmp.renameTo(dst)) {
                        tmp.copyTo(dst, overwrite = true)
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
                conn.getHeaderField("ETag")?.let { etag ->
                    prefs.edit().putString(PREF_ETAG, etag).apply()
                }
                mergeCatalogs(bundled, remote)
            } finally {
                conn.disconnect()
            }
        }.getOrElse { local }
    }

    fun clearRemoteCache(context: Context) {
        File(context.filesDir, CACHE_FILE).delete()
        SahlUi.prefs(context).edit().remove(PREF_ETAG).apply()
    }

    internal fun parseCatalogJson(json: String, fromRemote: Boolean): Catalog {
        val root = JSONObject(json)
        val schema = root.optInt("schemaVersion", 1)
        val arr = root.optJSONArray("apps") ?: JSONArray()
        val apps = ArrayList<CatalogApp>(arr.length())
        val seenIds = HashSet<String>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val pkg = o.optString("packageName").trim()
            val repo = o.optString("repo").trim()
            val nameEn = o.optString("nameEn").trim()
            val nameAr = o.optString("nameAr").trim()
            if (id.isEmpty() || !seenIds.add(id)) continue
            if (!VALID_PKG_REGEX.matches(pkg)) continue
            if (!VALID_REPO_REGEX.matches(repo)) continue
            if (nameEn.isEmpty()) continue
            // Security guard: remote catalog entries must belong to AliSherif1309 namespace
            if (fromRemote && !repo.startsWith("AliSherif1309/", ignoreCase = true)) continue

            apps.add(
                CatalogApp(
                    id = id,
                    packageName = pkg,
                    repo = repo,
                    nameEn = nameEn,
                    nameAr = nameAr,
                    summaryEn = o.optString("summaryEn").trim(),
                    summaryAr = o.optString("summaryAr").trim(),
                    category = o.optString("category", "system").trim().ifEmpty { "system" },
                    accent = o.optString("accent", "#0B5D4B").trim().ifEmpty { "#0B5D4B" },
                    apkMatch = o.optString("apkMatch").trim().takeIf { it.isNotEmpty() },
                    isTv = o.optBoolean("isTv", false),
                )
            )
        }
        return Catalog(
            schemaVersion = schema,
            signingCertSha256 = PINNED_SIGNING_CERT_SHA256,
            apps = apps,
            fromRemote = fromRemote,
        )
    }

    /**
     * Merges remote catalog updates with bundled apps so remote additions appear while ensuring
     * bundled apps are never accidentally dropped.
     */
    internal fun mergeCatalogs(bundled: Catalog, remote: Catalog): Catalog {
        val byPkg = LinkedHashMap<String, CatalogApp>()
        for (app in remote.apps) {
            byPkg[app.packageName] = app
        }
        for (app in bundled.apps) {
            if (!byPkg.containsKey(app.packageName)) {
                byPkg[app.packageName] = app
            }
        }
        return Catalog(
            schemaVersion = maxOf(bundled.schemaVersion, remote.schemaVersion),
            signingCertSha256 = PINNED_SIGNING_CERT_SHA256,
            apps = byPkg.values.toList(),
            fromRemote = true,
        )
    }

    private fun readBounded(conn: HttpURLConnection, limit: Int): String {
        val bytes = conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > limit) throw IOException("Catalog response too large")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        return String(bytes, Charsets.UTF_8)
    }
}
