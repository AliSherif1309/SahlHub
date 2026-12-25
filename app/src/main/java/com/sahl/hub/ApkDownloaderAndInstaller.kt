package com.sahl.hub

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

/**
 * Queries installed Sahl apps (using both `com.sahl.action.UNION_APP` dynamic discovery and
 * explicit `<queries>` — zero `QUERY_ALL_PACKAGES`), downloads release APKs from GitHub, and
 * verifies:
 * 1. SHA-256 digest against `SHA256SUMS(.txt)` (when published, or strictly required if enabled).
 * 2. Archive package ID matches the catalog entry (or valid Sahl namespace for auto-discovered apps).
 * 3. Archive signing certificate SHA-256 fingerprint matches the pinned `CN=Sahl Apps` key.
 */
object ApkDownloaderAndInstaller {

    const val ACTION_UNION_APP = "com.sahl.action.UNION_APP"

    private const val MAX_APK_BYTES = 250L * 1024L * 1024L
    private const val APK_DIR = "apks"

    sealed class VerifyError {
        object ShaMismatch : VerifyError()
        object ShaRequired : VerifyError()
        object SignatureMismatch : VerifyError()
        object PackageMismatch : VerifyError()
        data class DownloadFailed(val reason: String) : VerifyError()
    }

    data class DownloadResult(
        val success: Boolean,
        val apkFile: File? = null,
        val computedSha256: String? = null,
        val shaVerified: Boolean = false,
        val error: VerifyError? = null,
    )

    /**
     * Dynamically detects all installed Sahl Suite apps advertising `com.sahl.action.UNION_APP`
     * without requiring `QUERY_ALL_PACKAGES` or future manifest updates.
     */
    fun queryUnionInstalledPackages(context: Context): Map<String, InstalledInfo> {
        val pm = context.packageManager
        val intent = Intent(ACTION_UNION_APP)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrElse { emptyList() }

        val map = LinkedHashMap<String, InstalledInfo>()
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (map.containsKey(pkg)) continue
            val info = getInstalledInfoDirect(context, pkg)
            if (info.isInstalled) {
                map[pkg] = info
            }
        }
        return map
    }

    /**
     * Builds a lookup from normalized package suffix (e.g. `"clock"` from `"com.sahl.clock"`)
     * to exact installed package name so auto-discovered GitHub repos match installed apps.
     */
    fun buildUnionSuffixMap(unionInstalled: Map<String, InstalledInfo>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (pkg in unionInstalled.keys) {
            val tail = pkg.substringAfterLast('.').lowercase()
            if (tail.isNotEmpty()) {
                out[tail] = pkg
                if (tail.startsWith("sahl") && tail.length > 4) {
                    out[tail.removePrefix("sahl")] = pkg
                }
            }
        }
        return out
    }

    fun getInstalledInfo(
        context: Context,
        packageName: String,
        unionInstalled: Map<String, InstalledInfo> = emptyMap(),
    ): InstalledInfo {
        unionInstalled[packageName]?.let { return it }
        return getInstalledInfoDirect(context, packageName)
    }

    private fun getInstalledInfoDirect(context: Context, packageName: String): InstalledInfo {
        val pm = context.packageManager
        return try {
            val info = if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            val launchIntent = pm.getLaunchIntentForPackage(packageName)
            InstalledInfo(
                packageName = packageName,
                isInstalled = true,
                versionName = info.versionName ?: code.toString(),
                versionCode = code,
                canLaunch = launchIntent != null,
            )
        } catch (_: PackageManager.NameNotFoundException) {
            InstalledInfo(packageName = packageName, isInstalled = false)
        } catch (_: Exception) {
            InstalledInfo(packageName = packageName, isInstalled = false)
        }
    }

    fun launchApp(context: Context, packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun downloadAndVerify(
        context: Context,
        app: CatalogApp,
        release: ReleaseInfo,
        strictShaRequired: Boolean,
        onProgress: (Int) -> Unit,
    ): DownloadResult {
        if (!GitHubReleaseClient.isValidAssetUrl(app.repo, release.apkUrl)) {
            return DownloadResult(false, error = VerifyError.DownloadFailed("Untrusted asset URL"))
        }
        if (strictShaRequired && release.expectedSha256.isNullOrBlank()) {
            return DownloadResult(false, error = VerifyError.ShaRequired)
        }

        val dir = File(context.cacheDir, APK_DIR).apply { mkdirs() }
        val safeId = sanitizeId(app.id)
        val tmpFile = File(dir, "$safeId.tmp")
        val finalFile = File(dir, "$safeId.apk")
        tmpFile.delete()
        finalFile.delete()

        try {
            val computedSha = downloadWithSha256(release.apkUrl, tmpFile, onProgress)

            // Transition progress to -1 to indicate cryptographic verification phase
            onProgress(-1)

            // 1. Check SHA-256 against expected checksum when available
            val expectedSha = release.expectedSha256?.lowercase()
            val shaVerified = if (!expectedSha.isNullOrBlank()) {
                if (!constantTimeEquals(computedSha, expectedSha)) {
                    return DownloadResult(false, computedSha256 = computedSha, error = VerifyError.ShaMismatch)
                }
                true
            } else {
                if (strictShaRequired) {
                    return DownloadResult(false, computedSha256 = computedSha, error = VerifyError.ShaRequired)
                }
                false
            }

            // 2. Verify APK package ID and CN=Sahl Apps signing certificate fingerprint
            val sigCheck = verifyApkArchive(
                context = context,
                apkFile = tmpFile,
                app = app,
                expectedCertSha256 = CatalogRepository.PINNED_SIGNING_CERT_SHA256,
            )
            if (sigCheck != null) {
                return DownloadResult(false, computedSha256 = computedSha, error = sigCheck)
            }

            if (!tmpFile.renameTo(finalFile)) {
                return DownloadResult(false, error = VerifyError.DownloadFailed("Could not stage verified APK"))
            }

            return DownloadResult(
                success = true,
                apkFile = finalFile,
                computedSha256 = computedSha,
                shaVerified = shaVerified,
            )
        } catch (e: Exception) {
            return DownloadResult(
                success = false,
                error = VerifyError.DownloadFailed(e.message ?: "Network error"),
            )
        } finally {
            tmpFile.delete()
        }
    }

    private fun downloadWithSha256(
        startUrl: String,
        target: File,
        onProgress: (Int) -> Unit,
    ): String {
        var currentUrl = startUrl
        var conn: HttpURLConnection? = null
        for (hop in 0..5) {
            val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "SahlHub-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: run {
                    c.disconnect()
                    throw IOException("Missing redirect location")
                }
                val next = URI(currentUrl).resolve(loc).toString()
                c.disconnect()
                if (!GitHubReleaseClient.isAllowedDownloadRedirect(next)) {
                    throw IOException("Blocked untrusted redirect")
                }
                currentUrl = next
            } else {
                conn = c
                break
            }
        }

        val activeConn = conn ?: throw IOException("Too many redirects")
        try {
            if (activeConn.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP ${activeConn.responseCode}")
            }
            val contentLength = activeConn.contentLengthLong
            if (contentLength > MAX_APK_BYTES) throw IOException("APK exceeds maximum size")

            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var lastPercent = -1

            activeConn.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_APK_BYTES) throw IOException("APK exceeds maximum size")
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        if (contentLength > 0) {
                            val pct = ((total * 100L) / contentLength).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (total == 0L || (contentLength > 0 && total != contentLength)) {
                throw IOException("Incomplete download")
            }
            onProgress(100)
            return bytesToHex(digest.digest())
        } finally {
            activeConn.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApkArchive(
        context: Context,
        apkFile: File,
        app: CatalogApp,
        expectedCertSha256: String,
    ): VerifyError? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(apkFile.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(apkFile.path, flags)
        } ?: return VerifyError.SignatureMismatch

        val pkgOk = if (app.autoDiscovered) {
            val actual = archive.packageName.orEmpty()
            actual.startsWith("com.sahl.") || actual.startsWith("com.aly.")
        } else {
            archive.packageName == app.packageName
        }
        if (!pkgOk) {
            return VerifyError.PackageMismatch
        }

        val signers = if (Build.VERSION.SDK_INT >= 28) {
            archive.signingInfo?.apkContentsSigners
        } else {
            archive.signatures
        } ?: return VerifyError.SignatureMismatch

        if (signers.isEmpty()) return VerifyError.SignatureMismatch

        val expectedNorm = expectedCertSha256.lowercase()
        val matched = signers.any { sig ->
            val sha = sha256Hex(sig.toByteArray())
            constantTimeEquals(sha, expectedNorm)
        }
        return if (matched) null else VerifyError.SignatureMismatch
    }

    fun canRequestInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(activity: Activity) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${activity.packageName}"),
        )
        runCatching { activity.startActivity(intent) }
    }

    fun launchInstaller(activity: Activity, app: CatalogApp): Boolean {
        if (!canRequestInstalls(activity)) {
            openInstallPermissionSettings(activity)
            return false
        }
        val safeId = sanitizeId(app.id)
        val uri = Uri.parse("content://${activity.packageName}.apkprovider/$safeId.apk")
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { activity.startActivity(intent) }.isSuccess
    }

    fun cleanCachedApks(context: Context) {
        File(context.cacheDir, APK_DIR).listFiles()?.forEach { it.delete() }
    }

    internal fun sanitizeId(id: String): String =
        id.lowercase().replace(Regex("[^a-z0-9_]"), "_").ifEmpty { "app" }

    internal fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return bytesToHex(md.digest(bytes))
    }

    internal fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
            sb.append(Character.forDigit(b.toInt() and 0xF, 16))
        }
        return sb.toString()
    }

    internal fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }
}

/**
 * Serves ONLY verified APK files from `cacheDir/apks/` in read-only mode to Android's package installer.
 */
class ApkInstallProvider : ContentProvider() {
    private val safeNameRegex = Regex("^/[a-z0-9_]+\\.apk$")

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val path = uri.path ?: throw FileNotFoundException("Missing path")
        if (mode != "r" || !safeNameRegex.matches(path)) {
            throw FileNotFoundException("Disallowed APK path")
        }
        val ctx = context ?: throw FileNotFoundException("No context")
        val file = File(File(ctx.cacheDir, "apks"), path.removePrefix("/"))
        if (!file.isFile) throw FileNotFoundException("APK not found")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
