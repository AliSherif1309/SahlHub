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

data class InstalledInfo(
    val packageName: String,
    val isInstalled: Boolean,
    val versionName: String? = null,
    val versionCode: Long = 0L,
    val canLaunch: Boolean = false,
)

enum class CheckStatus {
    IDLE,
    CHECKING,
    OK,
    NO_RELEASE,
    ERROR,
}

data class AppEntryState(
    val app: CatalogApp,
    val installed: InstalledInfo,
    val release: ReleaseInfo? = null,
    val status: CheckStatus = CheckStatus.IDLE,
    val errorMessage: String? = null,
    val downloadProgress: Int? = null, // 0..100 while downloading, -1 while verifying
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

    /**
     * Auto-discovered GitHub repos are only surfaced once they have at least one published
     * GitHub Release with an APK asset (or are already installed on the device).
     */
    val isVisibleInList: Boolean
        get() = !app.autoDiscovered || release != null || installed.isInstalled
}
