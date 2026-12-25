package com.sahl.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SahlHubTests {

    @Test
    fun versionComparison_standardSemverAndNumeric() {
        assertTrue(VersionComparator.isRemoteNewer("1.81", 81, "v1.82"))
        assertFalse(VersionComparator.isRemoteNewer("1.82", 82, "v1.82"))
        assertFalse(VersionComparator.isRemoteNewer("1.83", 83, "v1.82"))

        assertTrue(VersionComparator.isRemoteNewer("0.4.9", 4, "v0.5.0"))
        assertFalse(VersionComparator.isRemoteNewer("0.5.0", 5, "v0.5.0"))

        assertTrue(VersionComparator.isRemoteNewer("1.0.24", 24, "v1.0.25"))
        assertFalse(VersionComparator.isRemoteNewer("1.3.9-49", 49, "v1.3.9"))
        assertTrue(VersionComparator.isRemoteNewer("1.3.8-48", 48, "v1.3.9"))
    }

    @Test
    fun versionComparison_buildTag() {
        assertTrue(VersionComparator.isRemoteNewer("1.0", 81, "build-82"))
        assertFalse(VersionComparator.isRemoteNewer("1.0", 82, "build-82"))
        assertTrue(VersionComparator.isRemoteNewer("build-80", 80, "build-82"))
        assertFalse(VersionComparator.isRemoteNewer("build-82", 82, "build-82"))
    }

    @Test
    fun selectBestApk_abiSplitsAndMultiApk() {
        val pdfAssets = listOf(
            ReleaseAsset("SahlPDF-arm64-v8a-v1.130.apk", "https://github.com/AliSherif1309/SahlPDF/releases/download/v1.130/SahlPDF-arm64-v8a-v1.130.apk", 18_000_000),
            ReleaseAsset("SahlPDF-armeabi-v7a-v1.130.apk", "https://github.com/AliSherif1309/SahlPDF/releases/download/v1.130/SahlPDF-armeabi-v7a-v1.130.apk", 16_000_000),
            ReleaseAsset("SahlPDF-v1.130.apk", "https://github.com/AliSherif1309/SahlPDF/releases/download/v1.130/SahlPDF-v1.130.apk", 31_000_000),
            ReleaseAsset("SHA256SUMS", "https://github.com/AliSherif1309/SahlPDF/releases/download/v1.130/SHA256SUMS", 458),
        )
        assertEquals(
            "SahlPDF-arm64-v8a-v1.130.apk",
            GitHubReleaseClient.selectBestApk(pdfAssets, null, listOf("arm64-v8a", "armeabi-v7a"))?.name,
        )
        assertEquals(
            "SahlPDF-v1.130.apk",
            GitHubReleaseClient.selectBestApk(pdfAssets, null, listOf("riscv64"))?.name,
        )

        val tvAssets = listOf(
            ReleaseAsset("SahlConnect.apk", "https://github.com/AliSherif1309/SahlTV-Launcher/releases/download/build-82/SahlConnect.apk", 1_000),
            ReleaseAsset("SahlTV.apk", "https://github.com/AliSherif1309/SahlTV-Launcher/releases/download/build-82/SahlTV.apk", 2_000),
            ReleaseAsset("SahlQuran.apk", "https://github.com/AliSherif1309/SahlTV-Launcher/releases/download/build-82/SahlQuran.apk", 3_000),
        )
        assertEquals(
            "SahlTV.apk",
            GitHubReleaseClient.selectBestApk(tvAssets, "SahlTV.apk", listOf("arm64-v8a"))?.name,
        )

        val syncAssets = listOf(
            ReleaseAsset("SahlSyncPC.exe", "https://github.com/AliSherif1309/SahlSync/releases/download/v1.3.9/SahlSyncPC.exe", 5_000),
            ReleaseAsset("SahlSync-v1.3.9-49.apk", "https://github.com/AliSherif1309/SahlSync/releases/download/v1.3.9/SahlSync-v1.3.9-49.apk", 4_000),
        )
        assertEquals(
            "SahlSync-v1.3.9-49.apk",
            GitHubReleaseClient.selectBestApk(syncAssets, "SahlSync-", listOf("arm64-v8a"))?.name,
        )
    }

    @Test
    fun parseSha256Sums_matchesExactBasename() {
        val multi = """
            2db95e10851a5b77fe13631e73b329dfa315dbb06e9265ea071bbbeaa2b4cb1a  SahlPDF-arm64-v8a-v1.130.apk
            79aad6de80a8e7b818cf0927ae8356f2a2a42ff88763f56914cbfca62d018355  SahlPDF-v1.130.apk
        """.trimIndent()
        assertEquals(
            "2db95e10851a5b77fe13631e73b329dfa315dbb06e9265ea071bbbeaa2b4cb1a",
            GitHubReleaseClient.parseSha256Sums(multi, "SahlPDF-arm64-v8a-v1.130.apk"),
        )
        assertNull(GitHubReleaseClient.parseSha256Sums(multi, "Other.apk"))

        val singleWithStar = "c198b509ff2b19fc4952bbe43047d37ff432be47e7d42ec63adbe2d4a15d20b0 *./SahlAdhan-v1.82.apk"
        assertEquals(
            "c198b509ff2b19fc4952bbe43047d37ff432be47e7d42ec63adbe2d4a15d20b0",
            GitHubReleaseClient.parseSha256Sums(singleWithStar, "SahlAdhan-v1.82.apk"),
        )
    }

    @Test
    fun extractShaFromBody_findsMarkdownChecksum() {
        val body = "Fix widget alignment\n\n**SHA-256 (`SahlAdhan-v1.82.apk`):** `c198b509ff2b19fc4952bbe43047d37ff432be47e7d42ec63adbe2d4a15d20b0`"
        assertEquals(
            "c198b509ff2b19fc4952bbe43047d37ff432be47e7d42ec63adbe2d4a15d20b0",
            GitHubReleaseClient.extractShaFromBody(body, "SahlAdhan-v1.82.apk"),
        )
    }

    @Test
    fun urlAllowlist_blocksUntrustedHostsAndTraversal() {
        assertTrue(
            GitHubReleaseClient.isValidAssetUrl(
                "AliSherif1309/SahlAdhan",
                "https://github.com/AliSherif1309/SahlAdhan/releases/download/v1.82/SahlAdhan-v1.82.apk",
            )
        )
        assertFalse(
            GitHubReleaseClient.isValidAssetUrl(
                "AliSherif1309/SahlAdhan",
                "https://evil.example/AliSherif1309/SahlAdhan/releases/download/v1.82/SahlAdhan-v1.82.apk",
            )
        )
        assertFalse(
            GitHubReleaseClient.isValidAssetUrl(
                "AliSherif1309/SahlAdhan",
                "https://github.com/AliSherif1309/SahlAdhan/releases/download/../other.apk",
            )
        )
        assertTrue(GitHubReleaseClient.isAllowedDownloadRedirect("https://objects.githubusercontent.com/github-production-release-asset-123/test"))
        assertFalse(GitHubReleaseClient.isAllowedDownloadRedirect("http://objects.githubusercontent.com/insecure"))
        assertFalse(GitHubReleaseClient.isAllowedDownloadRedirect("https://attacker.com/evil.apk"))
    }

    @Test
    fun catalogParsing_pinsSigningKeyAndFiltersUntrustedRemoteRepos() {
        val maliciousRemote = """
            {
              "schemaVersion": 2,
              "signingCertSha256": "0000000000000000000000000000000000000000000000000000000000000000",
              "apps": [
                {
                  "id": "good_app",
                  "packageName": "com.sahl.clock",
                  "repo": "AliSherif1309/SahlClock",
                  "nameEn": "Sahl Clock",
                  "nameAr": "سهل للساعة"
                },
                {
                  "id": "bad_app",
                  "packageName": "com.evil.app",
                  "repo": "attacker/EvilApp",
                  "nameEn": "Evil",
                  "nameAr": "Evil"
                }
              ]
            }
        """.trimIndent()
        val parsed = CatalogRepository.parseCatalogJson(maliciousRemote, fromRemote = true)
        assertEquals(CatalogRepository.PINNED_SIGNING_CERT_SHA256, parsed.signingCertSha256)
        assertEquals(1, parsed.apps.size)
        assertEquals("com.sahl.clock", parsed.apps.first().packageName)
    }

    @Test
    fun parseReleaseApiJson_extractsApkAndShaAsset() {
        val sampleJson = """
            {
              "tag_name": "v1.82",
              "name": "Sahl Adhan v1.82",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-25T18:28:33Z",
              "body": "Improvements",
              "assets": [
                {
                  "name": "SahlAdhan-v1.82.apk",
                  "size": 4500000,
                  "state": "uploaded",
                  "browser_download_url": "https://github.com/AliSherif1309/SahlAdhan/releases/download/v1.82/SahlAdhan-v1.82.apk"
                },
                {
                  "name": "SHA256SUMS.txt",
                  "size": 86,
                  "state": "uploaded",
                  "browser_download_url": "https://github.com/AliSherif1309/SahlAdhan/releases/download/v1.82/SHA256SUMS.txt"
                }
              ]
            }
        """.trimIndent()
        val rel = GitHubReleaseClient.parseReleaseApiJson(
            repo = "AliSherif1309/SahlAdhan",
            json = sampleJson,
            apkMatch = null,
            supportedAbis = listOf("arm64-v8a"),
            etag = "\"abc\"",
        )
        assertNotNull(rel)
        assertEquals("v1.82", rel!!.tagName)
        assertEquals("SahlAdhan-v1.82.apk", rel.apkName)
        assertEquals("SHA256SUMS.txt", rel.sha256AssetName)
    }

    @Test
    fun sha256AndConstantTimeCompare() {
        val hash = ApkDownloaderAndInstaller.sha256Hex("hello".toByteArray(Charsets.UTF_8))
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", hash)
        assertTrue(ApkDownloaderAndInstaller.constantTimeEquals(hash, hash))
        assertFalse(ApkDownloaderAndInstaller.constantTimeEquals(hash, hash.replaceFirst('2', '3')))
    }
}
