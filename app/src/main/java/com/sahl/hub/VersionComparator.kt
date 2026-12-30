package com.sahl.hub

/**
 * Compares installed Android versionName / versionCode against GitHub release tags across all
 * Sahl Suite conventions (e.g. `v1.82`, `v0.5.0`, `v1.3.9`, `build-82`, `1.3.9-49`).
 */
object VersionComparator {

    private val NUMERIC_VERSION = Regex("^[vV]?([0-9]+(?:\\.[0-9]+)*)(?:-[0-9A-Za-z._-]+)?$")
    private val BUILD_TAG = Regex("^(?:build|rev|r)[-_]?([0-9]+)$", RegexOption.IGNORE_CASE)

    /**
     * Parses a standard numeric dotted version like `v1.82`, `0.5.0`, or `1.3.9-49` into integer parts.
     */
    fun parseNumericParts(raw: String?): List<Int>? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val match = NUMERIC_VERSION.matchEntire(trimmed) ?: return null
        val core = match.groupValues[1]
        val parts = core.split('.').map { it.toIntOrNull() ?: return null }
        return parts.takeIf { it.isNotEmpty() }
    }

    /**
     * Parses a build-number tag like `build-82` into its integer build number.
     */
    fun parseBuildNumber(raw: String?): Long? {
        val trimmed = raw?.trim().orEmpty()
        val match = BUILD_TAG.matchEntire(trimmed) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    /**
     * Compares two standard dotted versions. Returns negative if [left] < [right], 0 if equal,
     * positive if [left] > [right], or null if either cannot be parsed as a dotted numeric version.
     */
    fun compareDotted(left: String?, right: String?): Int? {
        val a = parseNumericParts(left) ?: return null
        val b = parseNumericParts(right) ?: return null
        val len = maxOf(a.size, b.size)
        for (i in 0 until len) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    /**
     * Returns true when [remoteTag] represents a newer release than the installed app.
     */
    fun isRemoteNewer(
        installedVersionName: String?,
        installedVersionCode: Long,
        remoteTag: String?,
    ): Boolean {
        val tag = remoteTag?.trim().orEmpty()
        if (tag.isEmpty()) return false

        // Case 1: Standard dotted version tag (e.g. v1.82, v0.5.0, v1.3.9)
        val dottedCmp = compareDotted(tag, installedVersionName)
        if (dottedCmp != null) {
            return dottedCmp > 0
        }

        // Case 2: Build-number tag (e.g. build-82 for SahlTV-Launcher)
        val remoteBuild = parseBuildNumber(tag)
        if (remoteBuild != null) {
            val installedBuild = parseBuildNumber(installedVersionName)
            if (installedBuild != null) {
                return remoteBuild > installedBuild
            }
            if (installedVersionCode > 0L) {
                return remoteBuild > installedVersionCode
            }
        }

        // Fallback: if neither matches numeric conventions, compare case-insensitively after trimming leading 'v'.
        val cleanInstalled = installedVersionName?.trim()?.removePrefix("v")?.removePrefix("V").orEmpty()
        val cleanRemote = tag.removePrefix("v").removePrefix("V")
        return cleanInstalled.isNotEmpty() && cleanRemote.isNotEmpty() &&
            !cleanInstalled.equals(cleanRemote, ignoreCase = true)
    }

    /**
     * Returns true when [remoteTag] represents the same release as the installed app,
     * supporting both dotted semver tags (`v1.82`) and build-number tags (`build-82`).
     */
    fun isSameVersion(
        installedVersionName: String?,
        installedVersionCode: Long,
        remoteTag: String?,
    ): Boolean {
        val tag = remoteTag?.trim().orEmpty()
        if (tag.isEmpty()) return false

        val dottedCmp = compareDotted(tag, installedVersionName)
        if (dottedCmp != null) {
            return dottedCmp == 0
        }

        val remoteBuild = parseBuildNumber(tag)
        if (remoteBuild != null) {
            val installedBuild = parseBuildNumber(installedVersionName)
            if (installedBuild != null) {
                return remoteBuild == installedBuild
            }
            if (installedVersionCode > 0L) {
                return remoteBuild == installedVersionCode
            }
        }

        val cleanInstalled = installedVersionName?.trim()?.removePrefix("v")?.removePrefix("V").orEmpty()
        val cleanRemote = tag.removePrefix("v").removePrefix("V")
        return cleanInstalled.isNotEmpty() && cleanInstalled.equals(cleanRemote, ignoreCase = true)
    }

    fun formatTagDisplay(tag: String): String {
        val t = tag.trim()
        return if (t.startsWith("v", ignoreCase = true) || t.startsWith("build", ignoreCase = true)) t else "v$t"
    }
}
