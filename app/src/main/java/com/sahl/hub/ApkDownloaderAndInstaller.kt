package com.sahl.hub

import android.app.Activity
import android.app.PendingIntent
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Queries installed Sahl apps (using both `com.sahl.action.UNION_APP` dynamic discovery and
 * explicit `<queries>` — zero `QUERY_ALL_PACKAGES`), verifies on-device signing certificates,
 * downloads release APKs from GitHub with live speed/cancellation support, and verifies:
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
        object Cancelled : VerifyError()
        data class DownloadFailed(val reason: String) : VerifyError()
    }

    data class DownloadResult(
        val success: Boolean,
        val apkFile: File? = null,
        val computedSha256: String? = null,
        val shaVerified: Boolean = false,
        val error: VerifyError? = null,
    )

    private class DownloadCancelledException : IOException("Download cancelled")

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

    @Suppress("DEPRECATION")
    private fun getInstalledInfoDirect(context: Context, packageName: String): InstalledInfo {
        val pm = context.packageManager
        return try {
            val sigFlags = if (Build.VERSION.SDK_INT >= 28) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val info = if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(sigFlags.toLong()))
            } else {
                pm.getPackageInfo(packageName, sigFlags)
            }
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            val launchIntent = pm.getLaunchIntentForPackage(packageName)
            val signers = if (Build.VERSION.SDK_INT >= 28) {
                info.signingInfo?.apkContentsSigners
            } else {
                info.signatures
            }
            val expectedNorm = CatalogRepository.PINNED_SIGNING_CERT_SHA256.lowercase()
            val sigStatus = when {
                signers.isNullOrEmpty() -> SignatureStatus.UNKNOWN
                signers.any { sig -> constantTimeEquals(sha256Hex(sig.toByteArray()), expectedNorm) } ->
                    SignatureStatus.VERIFIED_SAHL
                else -> SignatureStatus.OTHER_KEY
            }
            InstalledInfo(
                packageName = packageName,
                isInstalled = true,
                versionName = info.versionName ?: code.toString(),
                versionCode = code,
                canLaunch = launchIntent != null,
                signatureStatus = sigStatus,
                installerPackage = getInstallerPackageNameCompat(context, packageName),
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

    fun uninstallApp(context: Context, packageName: String): Boolean {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun isNetworkConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun calculateCacheSizeBytes(context: Context): Long {
        var total = 0L
        File(context.cacheDir, APK_DIR).listFiles()?.forEach { if (it.isFile) total += it.length() }
        for (name in listOf("catalog_cache.json", "release_cache_v1.json", "discovered_repos_v1.json")) {
            val f = File(context.filesDir, name)
            if (f.isFile) total += f.length()
        }
        return total
    }

    fun downloadAndVerify(
        context: Context,
        app: CatalogApp,
        release: ReleaseInfo,
        strictShaRequired: Boolean,
        isCancelled: () -> Boolean = { false },
        onProgress: (DownloadProgress) -> Unit,
    ): DownloadResult {
        if (isCancelled()) {
            return DownloadResult(false, error = VerifyError.Cancelled)
        }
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
            val computedSha = downloadWithSha256(
                startUrl = release.apkUrl,
                expectedSize = release.apkSizeBytes,
                target = tmpFile,
                isCancelled = isCancelled,
                onProgress = onProgress,
            )

            if (isCancelled()) {
                return DownloadResult(false, error = VerifyError.Cancelled)
            }

            onProgress(DownloadProgress(phase = DownloadPhase.VERIFYING, percent = 100))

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
        } catch (_: DownloadCancelledException) {
            return DownloadResult(false, error = VerifyError.Cancelled)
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
        expectedSize: Long,
        target: File,
        isCancelled: () -> Boolean,
        onProgress: (DownloadProgress) -> Unit,
    ): String {
        var currentUrl = startUrl
        var conn: HttpURLConnection? = null
        for (hop in 0..5) {
            if (isCancelled()) throw DownloadCancelledException()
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
            val contentLength = activeConn.contentLengthLong.takeIf { it > 0L } ?: expectedSize.coerceAtLeast(0L)
            if (contentLength > MAX_APK_BYTES) throw IOException("APK exceeds maximum size")

            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val startedMs = SystemClock.elapsedRealtime()
            var lastEmitMs = 0L
            var lastPercent = -1

            onProgress(
                DownloadProgress(
                    phase = DownloadPhase.DOWNLOADING,
                    percent = 0,
                    bytesDownloaded = 0L,
                    totalBytes = contentLength,
                    speedBytesPerSec = 0L,
                )
            )

            activeConn.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (isCancelled()) throw DownloadCancelledException()
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_APK_BYTES) throw IOException("APK exceeds maximum size")
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)

                        val now = SystemClock.elapsedRealtime()
                        val pct = if (contentLength > 0) ((total * 100L) / contentLength).toInt().coerceIn(0, 100) else 0
                        if (pct != lastPercent && (now - lastEmitMs >= 120L || pct == 100)) {
                            lastPercent = pct
                            lastEmitMs = now
                            val elapsedSec = ((now - startedMs).coerceAtLeast(100L)) / 1000.0
                            val speed = (total / elapsedSec).toLong()
                            onProgress(
                                DownloadProgress(
                                    phase = DownloadPhase.DOWNLOADING,
                                    percent = pct,
                                    bytesDownloaded = total,
                                    totalBytes = contentLength,
                                    speedBytesPerSec = speed,
                                )
                            )
                        }
                    }
                }
            }
            if (isCancelled()) throw DownloadCancelledException()
            val exactHeaderLen = activeConn.contentLengthLong
            if (total == 0L || (exactHeaderLen > 0 && total != exactHeaderLen)) {
                throw IOException("Incomplete download")
            }
            val totalElapsedSec = ((SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(100L)) / 1000.0
            onProgress(
                DownloadProgress(
                    phase = DownloadPhase.DOWNLOADING,
                    percent = 100,
                    bytesDownloaded = total,
                    totalBytes = total,
                    speedBytesPerSec = (total / totalElapsedSec).toLong(),
                )
            )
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

    fun openAppInfoSettings(context: Context, packageName: String): Boolean {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun buildShareAppIntent(appName: String, url: String, message: String): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, appName)
            putExtra(Intent.EXTRA_TEXT, message.ifBlank { "$appName\n$url" })
        }

    fun isTvDevice(context: Context): Boolean {
        val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    fun getInstallerPackageNameCompat(context: Context, packageName: String): String? =
        runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= 30) {
                pm.getInstallSourceInfo(packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(packageName)
            }
        }.getOrNull()

    fun cleanupApkFile(file: File?): Boolean {
        if (file == null || !file.exists()) return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    fun cleanupApkForApp(context: Context, appId: String): Boolean {
        val dir = File(context.cacheDir, APK_DIR)
        val safeId = sanitizeId(appId)
        val tmpDeleted = cleanupApkFile(File(dir, "$safeId.tmp"))
        val apkDeleted = cleanupApkFile(File(dir, "$safeId.apk"))
        return tmpDeleted || apkDeleted
    }

    sealed class SessionInstallResult {
        object Success : SessionInstallResult()
        data class Cancelled(val message: String?) : SessionInstallResult()
        data class Failed(val message: String?) : SessionInstallResult()
    }

    private data class PendingSession(
        val appId: String,
        val apkFile: File,
        val latch: CountDownLatch,
        val hostActivity: WeakReference<Activity>,
        @Volatile var result: SessionInstallResult? = null,
    )

    private val pendingSessions = ConcurrentHashMap<Int, PendingSession>()

    internal fun onPackageInstallCallback(
        context: Context,
        sessionId: Int,
        status: Int,
        statusMessage: String?,
        confirmIntent: Intent?,
    ) {
        val pending = pendingSessions[sessionId]
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirmIntent != null) {
            val activity = pending?.hostActivity?.get()
            if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { activity.startActivity(confirmIntent) }.onFailure {
                    pending.result = SessionInstallResult.Failed(it.message ?: statusMessage)
                    cleanupApkFile(pending.apkFile)
                    pendingSessions.remove(sessionId)
                    pending.latch.countDown()
                }
            } else {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val started = runCatching { context.startActivity(confirmIntent) }.isSuccess
                if (!started && pending != null) {
                    pending.result = SessionInstallResult.Failed(statusMessage ?: "Confirmation unavailable")
                    cleanupApkFile(pending.apkFile)
                    pendingSessions.remove(sessionId)
                    pending.latch.countDown()
                }
            }
            return
        }

        if (pending != null) {
            pending.result = when (status) {
                PackageInstaller.STATUS_SUCCESS -> SessionInstallResult.Success
                PackageInstaller.STATUS_FAILURE_ABORTED -> SessionInstallResult.Cancelled(statusMessage)
                else -> SessionInstallResult.Failed(statusMessage)
            }
            cleanupApkFile(pending.apkFile)
            pendingSessions.remove(sessionId)
            pending.latch.countDown()
        }
    }

    /**
     * Installs or updates a verified local APK through `PackageInstaller.Session`.
     *
     * On Android 12+ (API 31+), sets `USER_ACTION_NOT_REQUIRED` when updating an app whose
     * installer matches Sahl Hub, enabling silent seamless updates. Always deletes the temporary
     * `.apk` file right after the session completes, fails, or is cancelled.
     */
    fun installViaPackageInstallerBlocking(
        activity: Activity,
        app: CatalogApp,
        apkFile: File,
        isUpdate: Boolean,
        timeoutMinutes: Long = 5,
    ): SessionInstallResult {
        if (!canRequestInstalls(activity)) {
            cleanupApkFile(apkFile)
            return SessionInstallResult.Failed("Install permission required")
        }
        val appContext = activity.applicationContext
        val installer = appContext.packageManager.packageInstaller
        val installerPkg = if (isUpdate) getInstallerPackageNameCompat(appContext, app.packageName) else null
        val useSilent = BatchInstallQueue.shouldUseSilentUpdate(
            sdkInt = Build.VERSION.SDK_INT,
            installerPackageName = installerPkg,
            selfPackageName = appContext.packageName,
            isUpdate = isUpdate,
        )

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(
                    if (useSilent) {
                        PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                    } else {
                        PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                    }
                )
            }
        }

        var sessionId = -1
        var session: PackageInstaller.Session? = null
        val latch = CountDownLatch(1)

        return try {
            sessionId = installer.createSession(params)
            val pending = PendingSession(
                appId = app.id,
                apkFile = apkFile,
                latch = latch,
                hostActivity = WeakReference(activity),
            )
            pendingSessions[sessionId] = pending

            val activeSession = installer.openSession(sessionId)
            session = activeSession
            activeSession.openWrite("${sanitizeId(app.id)}.apk", 0, apkFile.length()).use { out ->
                FileInputStream(apkFile).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                activeSession.fsync(out)
            }

            val callbackIntent = Intent(appContext, PackageInstallResultReceiver::class.java).apply {
                putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            }
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val sender = PendingIntent.getBroadcast(appContext, sessionId, callbackIntent, piFlags).intentSender

            activeSession.commit(sender)
            activeSession.close()
            session = null

            val finished = latch.await(timeoutMinutes, TimeUnit.MINUTES)
            if (!finished) {
                pendingSessions.remove(sessionId)
                cleanupApkFile(apkFile)
                SessionInstallResult.Cancelled("Timed out waiting for installer")
            } else {
                pending.result ?: SessionInstallResult.Failed("Unknown install result")
            }
        } catch (e: Exception) {
            if (sessionId != -1) {
                pendingSessions.remove(sessionId)
                runCatching { installer.abandonSession(sessionId) }
            }
            cleanupApkFile(apkFile)
            SessionInstallResult.Failed(e.message ?: "Installer error")
        } finally {
            runCatching { session?.close() }
        }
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

/**
 * Receives `PackageInstaller.Session.commit()` status callbacks so Sahl Hub can drive
 * sequential batch installs, silent API 31+ updates, and automatic APK cache cleanup.
 */
class PackageInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (sessionId == -1) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val confirmIntent = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        ApkDownloaderAndInstaller.onPackageInstallCallback(context, sessionId, status, message, confirmIntent)
    }
}
