package com.sahl.hub

data class CatalogApp(
    val id: String,
    val packageName: String,
    val repo: String,
    val nameEn: String,
    val nameAr: String,
    val summaryEn: String,
    val summaryAr: String,
    val category: String,
    val accent: String,
    val apkMatch: String? = null,
    val isTv: Boolean = false,
    val autoDiscovered: Boolean = false,
) {
    fun displayName(arabic: Boolean): String =
        if (arabic && nameAr.isNotBlank()) nameAr else nameEn

    fun displaySummary(arabic: Boolean): String =
        if (arabic && summaryAr.isNotBlank()) summaryAr else summaryEn
}

data class Catalog(
    val schemaVersion: Int,
    val signingCertSha256: String,
    val apps: List<CatalogApp>,
    val fromRemote: Boolean,
)

data class DiscoveredRepo(
    val name: String,
    val fullName: String,
    val description: String,
    val htmlUrl: String,
)

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val state: String = "uploaded",
)

data class ReleaseInfo(
    val repo: String,
    val tagName: String,
    val releaseName: String,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256AssetName: String?,
    val sha256AssetUrl: String?,
    val expectedSha256: String?,
    val releaseNotes: String,
    val publishedAt: String,
    val pageUrl: String,
    val fetchedAtMs: Long,
    val etag: String?,
)

enum class SignatureStatus {
    NOT_INSTALLED,
    VERIFIED_SAHL,
    OTHER_KEY,
    UNKNOWN,
}

data class InstalledInfo(
    val packageName: String,
    val isInstalled: Boolean,
    val versionName: String? = null,
    val versionCode: Long = 0L,
    val canLaunch: Boolean = false,
    val signatureStatus: SignatureStatus = SignatureStatus.NOT_INSTALLED,
    val installerPackage: String? = null,
) {
    fun supportsSilentUpdate(sdkInt: Int, selfPackageName: String = BatchInstallQueue.SELF_PACKAGE_NAME): Boolean =
        isInstalled && BatchInstallQueue.shouldUseSilentUpdate(
            sdkInt = sdkInt,
            installerPackageName = installerPackage,
            selfPackageName = selfPackageName,
            isUpdate = true,
        )
}

enum class CheckStatus {
    IDLE,
    CHECKING,
    OK,
    NO_RELEASE,
    ERROR,
}

enum class DownloadPhase {
    QUEUED,
    DOWNLOADING,
    VERIFYING,
    INSTALLING,
}

data class DownloadProgress(
    val phase: DownloadPhase,
    val percent: Int = 0, // 0..100 when DOWNLOADING
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
)

enum class SortMode {
    SMART,
    RECENT,
    NAME,
    SIZE,
}

enum class MainTab {
    STORE,
    UPDATES,
    MY_APPS,
}

data class StarterPack(
    val id: String,
    val titleEn: String,
    val titleAr: String,
    val descEn: String,
    val descAr: String,
    val accentHex: String,
    val packageNames: List<String>,
) {
    fun displayTitle(arabic: Boolean): String = if (arabic) titleAr else titleEn
    fun displayDesc(arabic: Boolean): String = if (arabic) descAr else descEn
}

data class RateLimitInfo(
    val remaining: Int = -1,
    val limit: Int = -1,
    val resetEpochSec: Long = 0L,
    val usedWebFallback: Boolean = false,
)

data class AppEntryState(
    val app: CatalogApp,
    val installed: InstalledInfo,
    val release: ReleaseInfo? = null,
    val status: CheckStatus = CheckStatus.IDLE,
    val errorMessage: String? = null,
    val downloadProgress: DownloadProgress? = null,
) {
    val hasUpdate: Boolean
        get() {
            if (!installed.isInstalled || release == null) return false
            return VersionComparator.isRemoteNewer(
                installedVersionName = installed.versionName,
                installedVersionCode = installed.versionCode,
                remoteTag = release.tagName,
            )
        }

    val isUpToDate: Boolean
        get() = installed.isInstalled && release != null && !hasUpdate

    val hasSignatureMismatch: Boolean
        get() = installed.isInstalled && installed.signatureStatus == SignatureStatus.OTHER_KEY

    /**
     * Auto-discovered GitHub repos are only surfaced once they have at least one published
     * GitHub Release with an APK asset (or are already installed on the device).
     */
    val isVisibleInList: Boolean
        get() = !app.autoDiscovered || release != null || installed.isInstalled
}
