package com.sahl.hub

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
                  "nameAr": "ساعة سهل"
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

    @Test
    fun backgroundFilter_onlyChecksInstalledApps() {
        val apps = listOf(
            CatalogApp("sahl_adhan", "com.sahl.adhan", "AliSherif1309/SahlAdhan", "Sahl Adhan", "سهل للأذان", "", "", "islamic", "#0B5D4B"),
            CatalogApp("sahl_notes", "com.sahl.notes", "AliSherif1309/SahlNotes", "Sahl Notes", "سهل للملاحظات", "", "", "productivity", "#9A6B1E"),
            CatalogApp("sahl_clock", "com.sahl.clock", "AliSherif1309/SahlClock", "Sahl Clock", "ساعة سهل", "", "", "productivity", "#2C6358"),
        )
        val installedSet = setOf("com.sahl.adhan", "com.sahl.notes")
        val filtered = UpdateCheckWorker.filterInstalledForBackground(apps) { pkg ->
            if (pkg in installedSet) {
                InstalledInfo(pkg, isInstalled = true, versionName = "1.0", versionCode = 1)
            } else {
                InstalledInfo(pkg, isInstalled = false)
            }
        }
        assertEquals(2, filtered.size)
        assertEquals(listOf("com.sahl.adhan", "com.sahl.notes"), filtered.map { it.first.packageName })
    }

    @Test
    fun workManagerConstraints_enforceBatteryNotLowAndWifiOnly() {
        val wifiConstraints = UpdateScheduler.buildConstraints(wifiOnly = true)
        assertTrue(wifiConstraints.requiresBatteryNotLow())
        assertEquals(NetworkType.UNMETERED, wifiConstraints.requiredNetworkType)

        val anyNetConstraints = UpdateScheduler.buildConstraints(wifiOnly = false)
        assertTrue(anyNetConstraints.requiresBatteryNotLow())
        assertEquals(NetworkType.CONNECTED, anyNetConstraints.requiredNetworkType)

        assertEquals(SahlUi.INTERVAL_OFF, UpdateScheduler.normalizeIntervalHours(0L))
        assertEquals(SahlUi.INTERVAL_12H, UpdateScheduler.normalizeIntervalHours(12L))
        assertEquals(SahlUi.INTERVAL_24H, UpdateScheduler.normalizeIntervalHours(24L))
        assertEquals(SahlUi.INTERVAL_WEEKLY, UpdateScheduler.normalizeIntervalHours(168L))
        assertEquals(SahlUi.INTERVAL_24H, UpdateScheduler.normalizeIntervalHours(6L))
    }

    @Test
    fun repoDiscovery_filtersForksArchivedPrivateAndNonSahlRepos() {
        val json = """
            [
              {"name": "SahlClock", "full_name": "AliSherif1309/SahlClock", "description": "Alarms and timers", "private": false, "fork": false, "archived": false, "html_url": "https://github.com/AliSherif1309/SahlClock"},
              {"name": "SahlForked", "full_name": "AliSherif1309/SahlForked", "description": "Fork", "private": false, "fork": true, "archived": false},
              {"name": "SahlArchived", "full_name": "AliSherif1309/SahlArchived", "description": "Old", "private": false, "fork": false, "archived": true},
              {"name": "SahlPrivate", "full_name": "AliSherif1309/SahlPrivate", "description": "Secret", "private": true, "fork": false, "archived": false},
              {"name": "OtherProject", "full_name": "AliSherif1309/OtherProject", "description": "Not Sahl", "private": false, "fork": false, "archived": false},
              {"name": "SahlEvil", "full_name": "someoneelse/SahlEvil", "description": "Wrong owner", "private": false, "fork": false, "archived": false}
            ]
        """.trimIndent()
        val found = GitHubRepoDiscovery.parseSahlReposJson(json)
        assertEquals(1, found.size)
        assertEquals("AliSherif1309/SahlClock", found.first().fullName)
        assertEquals("Alarms and timers", found.first().description)
    }

    @Test
    fun repoDiscovery_etag304ReturnsCachedWithZeroQuota() {
        val cached = listOf(
            DiscoveredRepo("SahlMusic", "AliSherif1309/SahlMusic", "Offline audio player", "https://github.com/AliSherif1309/SahlMusic")
        )
        var sentEtag: String? = null
        val res = GitHubRepoDiscovery.syncWithTransport(cached = cached, savedEtag = "\"etag-123\"") { etag ->
            sentEtag = etag
            GitHubRepoDiscovery.HttpResult(code = 304)
        }
        assertEquals("\"etag-123\"", sentEtag)
        assertTrue(res.fromNotModified)
        assertEquals(cached, res.repos)
    }

    @Test
    fun repoDiscovery_mergesWithoutDuplicatesAndHidesAutoDiscoveredWithoutRelease() {
        val curated = listOf(
            CatalogApp("sahl_adhan", "com.sahl.adhan", "AliSherif1309/SahlAdhan", "Sahl Adhan", "سهل للأذان", "Prayer times", "مواقيت الصلاة", "islamic", "#0B5D4B"),
        )
        val discovered = listOf(
            DiscoveredRepo("SahlAdhan", "AliSherif1309/SahlAdhan", "Duplicate of curated", "https://github.com/AliSherif1309/SahlAdhan"),
            DiscoveredRepo("SahlMusic", "AliSherif1309/SahlMusic", "Offline audio player", "https://github.com/AliSherif1309/SahlMusic"),
            DiscoveredRepo("SahlRadio", "AliSherif1309/SahlRadio", "Quran radio", "https://github.com/AliSherif1309/SahlRadio"),
        )
        val unionSuffix = mapOf("radio" to "com.aly.sahlradio")
        val merged = GitHubRepoDiscovery.mergeWithCatalog(curated, discovered, unionSuffix)

        assertEquals(3, merged.size)
        // Curated entry preserved without duplication
        assertEquals("سهل للأذان", merged[0].nameAr)
        assertFalse(merged[0].autoDiscovered)

        // Auto-discovered entry inferred cleanly
        val music = merged.first { it.repo == "AliSherif1309/SahlMusic" }
        assertEquals("com.sahl.music", music.packageName)
        assertEquals("Sahl Music", music.nameEn)
        assertTrue(music.autoDiscovered)

        // Union suffix matched exact installed package ID
        val radio = merged.first { it.repo == "AliSherif1309/SahlRadio" }
        assertEquals("com.aly.sahlradio", radio.packageName)

        // Auto-discovered app without release and not installed must NOT surface in UI list
        val wipState = AppEntryState(app = music, installed = InstalledInfo(music.packageName, false), release = null, status = CheckStatus.NO_RELEASE)
        assertFalse(wipState.isVisibleInList)

        // Once it has a published APK release, it surfaces cleanly
        val releasedState = wipState.copy(
            release = ReleaseInfo(
                repo = music.repo,
                tagName = "v1.0",
                releaseName = "Sahl Music v1.0",
                apkName = "SahlMusic-v1.0.apk",
                apkUrl = "https://github.com/AliSherif1309/SahlMusic/releases/download/v1.0/SahlMusic-v1.0.apk",
                apkSizeBytes = 2_000_000,
                sha256AssetName = "SHA256SUMS.txt",
                sha256AssetUrl = "https://github.com/AliSherif1309/SahlMusic/releases/download/v1.0/SHA256SUMS.txt",
                expectedSha256 = "abcd",
                releaseNotes = "",
                publishedAt = "",
                pageUrl = "https://github.com/AliSherif1309/SahlMusic/releases/tag/v1.0",
                fetchedAtMs = 1L,
                etag = null,
            ),
            status = CheckStatus.OK,
        )
        assertTrue(releasedState.isVisibleInList)
    }

    @Test
    fun numeralFormatter_convertsBetweenWesternAndEasternArabic() {
        assertEquals("١٢٣.٤٥", NumeralFormatter.formatDigits("123.45", arabicNumerals = true))
        assertEquals("123.45", NumeralFormatter.formatDigits("١٢٣.٤٥", arabicNumerals = false))
    }

    @Test
    fun stringsXml_enAndArHaveExactKeyParity() {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        val resDir = candidates.firstOrNull { it.isDirectory }
        assertNotNull("Could not locate res directory", resDir)

        val enFile = File(resDir!!, "values/strings.xml")
        val arFile = File(resDir, "values-ar/strings.xml")
        assertTrue(enFile.isFile)
        assertTrue(arFile.isFile)

        val nameRegex = Regex("""<string\s+name="([^"]+)"""")
        val enKeys = nameRegex.findAll(enFile.readText(Charsets.UTF_8)).map { it.groupValues[1] }.toSet()
        val arKeys = nameRegex.findAll(arFile.readText(Charsets.UTF_8)).map { it.groupValues[1] }.toSet()

        assertEquals("Missing Arabic translations: ${enKeys - arKeys}", emptySet<String>(), enKeys - arKeys)
        assertEquals("Extra Arabic keys not in English: ${arKeys - enKeys}", emptySet<String>(), arKeys - enKeys)
    }

    @Test
    fun bundledCatalogMatchesRootAndIncludesSahlNotesAndNewSuiteApps() {
        val rootCandidates = listOf(File("../catalog.json"), File("catalog.json"))
        val assetCandidates = listOf(File("src/main/assets/catalog.json"), File("app/src/main/assets/catalog.json"))
        val rootFile = rootCandidates.firstOrNull { it.isFile }
        val assetFile = assetCandidates.firstOrNull { it.isFile }
        assertNotNull(rootFile)
        assertNotNull(assetFile)

        val rootText = rootFile!!.readText(Charsets.UTF_8)
        val assetText = assetFile!!.readText(Charsets.UTF_8)
        assertEquals("Root catalog.json and assets/catalog.json must match", rootText, assetText)

        val catalog = CatalogRepository.parseCatalogJson(rootText, fromRemote = false)
        val pkgs = catalog.apps.map { it.packageName }.toSet()
        assertTrue(pkgs.contains("com.sahl.notes"))
        assertTrue(pkgs.contains("com.sahl.clock"))
        assertTrue(pkgs.contains("com.sahl.calc"))
        assertTrue(pkgs.contains("com.sahl.weather"))
        assertTrue(pkgs.contains("com.sahl.calendar"))
        assertTrue(pkgs.contains("com.sahl.recorder"))
    }

    private fun sampleRelease(repo: String, tag: String = "v2.0", notes: String = "New features"): ReleaseInfo =
        ReleaseInfo(
            repo = repo,
            tagName = tag,
            releaseName = tag,
            apkName = "app.apk",
            apkUrl = "https://github.com/$repo/releases/download/$tag/app.apk",
            apkSizeBytes = 5_000_000,
            sha256AssetName = "SHA256SUMS.txt",
            sha256AssetUrl = "https://github.com/$repo/releases/download/$tag/SHA256SUMS.txt",
            expectedSha256 = "abcd",
            releaseNotes = notes,
            publishedAt = "2026-12-25T12:00:00Z",
            pageUrl = "https://github.com/$repo/releases/tag/$tag",
            fetchedAtMs = 1L,
            etag = null,
        )

    @Test
    fun batchQueueOrdering_alwaysSchedulesSahlHubSelfUpdateLast() {
        val hub = CatalogApp("sahl_hub", "com.sahl.hub", "AliSherif1309/SahlHub", "Sahl Hub", "سهل هب", "", "", "system", "#0B5D4B")
        val maps = CatalogApp("sahl_maps", "com.sahl.maps", "AliSherif1309/SahlMaps", "Sahl Maps", "خرائط سهل", "", "", "system", "#0B5D4B")
        val adhan = CatalogApp("sahl_adhan", "com.sahl.adhan", "AliSherif1309/SahlAdhan", "Sahl Adhan", "سهل للأذان", "", "", "islamic", "#0B5D4B")
        val upToDate = CatalogApp("sahl_notes", "com.sahl.notes", "AliSherif1309/SahlNotes", "Sahl Notes", "ملاحظات سهل", "", "", "productivity", "#0B5D4B")

        val items = listOf(
            AppEntryState(hub, InstalledInfo(hub.packageName, true, "1.2", 2), sampleRelease(hub.repo, "v1.3")),
            AppEntryState(maps, InstalledInfo(maps.packageName, true, "1.0", 1), sampleRelease(maps.repo, "v1.1")),
            AppEntryState(adhan, InstalledInfo(adhan.packageName, true, "1.0", 1), sampleRelease(adhan.repo, "v1.5")),
            AppEntryState(upToDate, InstalledInfo(upToDate.packageName, true, "2.0", 2), sampleRelease(upToDate.repo, "v2.0")),
        )

        val ordered = BatchInstallQueue.orderForUpdateBatch(items, selfPackageName = "com.sahl.hub")
        assertEquals(3, ordered.size)
        assertEquals("com.sahl.adhan", ordered[0].app.packageName)
        assertEquals("com.sahl.maps", ordered[1].app.packageName)
        assertEquals("com.sahl.hub", ordered.last().app.packageName)
    }

    @Test
    fun installAll_excludesTvOnlyAppsOnPhonesByDefault() {
        val tv = CatalogApp("sahl_tv", "com.sahl.tv", "AliSherif1309/SahlTV-Launcher", "Sahl TV", "تلفاز سهل", "", "", "media", "#0B5D4B", isTv = true)
        val tvByPkg = CatalogApp("sahl_tv_alt", "com.sahl.tv", "AliSherif1309/SahlTV-Alt", "Sahl TV Alt", "تلفاز سهل", "", "", "media", "#0B5D4B", isTv = false)
        val phoneApp = CatalogApp("sahl_calc", "com.sahl.calc", "AliSherif1309/SahlCalc", "Sahl Calc", "آلة حاسبة", "", "", "productivity", "#0B5D4B")
        val alreadyInstalled = CatalogApp("sahl_notes", "com.sahl.notes", "AliSherif1309/SahlNotes", "Sahl Notes", "ملاحظات", "", "", "productivity", "#0B5D4B")

        val items = listOf(
            AppEntryState(tv, InstalledInfo(tv.packageName, false), sampleRelease(tv.repo)),
            AppEntryState(tvByPkg, InstalledInfo(tvByPkg.packageName, false), sampleRelease(tvByPkg.repo)),
            AppEntryState(phoneApp, InstalledInfo(phoneApp.packageName, false), sampleRelease(phoneApp.repo)),
            AppEntryState(alreadyInstalled, InstalledInfo(alreadyInstalled.packageName, true, "1.0", 1), sampleRelease(alreadyInstalled.repo)),
        )

        val phoneEligible = BatchInstallQueue.eligibleForInstallAll(items, isTvDevice = false)
        assertEquals(listOf("com.sahl.calc"), phoneEligible.map { it.app.packageName })

        val tvEligible = BatchInstallQueue.eligibleForInstallAll(items, isTvDevice = true)
        assertEquals(3, tvEligible.size)
    }

    @Test
    fun batchQueue_continuesOnPartialFailureAndStopsWhenCancelled() {
        val a = AppEntryState(
            CatalogApp("a", "com.sahl.a", "AliSherif1309/SahlA", "A", "أ", "", "", "system", "#0B5D4B"),
            InstalledInfo("com.sahl.a", true, "1.0", 1),
            sampleRelease("AliSherif1309/SahlA", "v2.0"),
        )
        val b = AppEntryState(
            CatalogApp("b", "com.sahl.b", "AliSherif1309/SahlB", "B", "ب", "", "", "system", "#0B5D4B"),
            InstalledInfo("com.sahl.b", true, "1.0", 1),
            sampleRelease("AliSherif1309/SahlB", "v2.0"),
        )
        val c = AppEntryState(
            CatalogApp("c", "com.sahl.c", "AliSherif1309/SahlC", "C", "ج", "", "", "system", "#0B5D4B"),
            InstalledInfo("com.sahl.c", true, "1.0", 1),
            sampleRelease("AliSherif1309/SahlC", "v2.0"),
        )

        val summary = BatchInstallQueue.runSequential(
            mode = BatchMode.UPDATE,
            items = listOf(a, b, c),
            isCancelled = { false },
        ) { _, _, item ->
            if (item.app.packageName == "com.sahl.b") {
                BatchItemOutcome(item.app.packageName, succeeded = false, errorMessage = "network error")
            } else {
                BatchItemOutcome(item.app.packageName, succeeded = true)
            }
        }
        assertFalse(summary.cancelled)
        assertEquals(3, summary.total)
        assertEquals(2, summary.succeeded)
        assertEquals(1, summary.failed)
        assertEquals(0, summary.skipped)

        var cancelFlag = false
        val cancelledSummary = BatchInstallQueue.runSequential(
            mode = BatchMode.UPDATE,
            items = listOf(a, b, c),
            isCancelled = { cancelFlag },
        ) { idx, _, item ->
            if (idx == 1) cancelFlag = true
            BatchItemOutcome(item.app.packageName, succeeded = true)
        }
        assertTrue(cancelledSummary.cancelled)
        assertEquals(1, cancelledSummary.succeeded)
        assertEquals(2, cancelledSummary.skipped)
    }

    @Test
    fun filterChipsAndArabicNormalizedSearch_matchAccurately() {
        val adhan = AppEntryState(
            CatalogApp("sahl_adhan", "com.sahl.adhan", "AliSherif1309/SahlAdhan", "Sahl Adhan", "سَهْل للأَذَان", "Prayer times", "مواقيت الصلاة", "islamic", "#0B5D4B"),
            InstalledInfo("com.sahl.adhan", true, "1.0", 1),
            sampleRelease("AliSherif1309/SahlAdhan", "v1.2"),
        )
        val tv = AppEntryState(
            CatalogApp("sahl_tv", "com.sahl.tv", "AliSherif1309/SahlTV-Launcher", "Sahl TV", "تلفاز سهل", "Smart TV launcher", "واجهة التلفزيون", "media", "#0B5D4B", isTv = true),
            InstalledInfo("com.sahl.tv", false),
            sampleRelease("AliSherif1309/SahlTV-Launcher", "v1.0"),
        )

        // Arabic normalization: alef without hamza + no tashkeel + taa marbuta -> haa
        assertTrue(BatchInstallQueue.matchesSearchAndFilter(adhan, StoreFilter.ALL, "اذان"))
        assertTrue(BatchInstallQueue.matchesSearchAndFilter(adhan, StoreFilter.ALL, "أَذَان"))
        assertTrue(BatchInstallQueue.matchesSearchAndFilter(adhan, StoreFilter.UPDATES, "الصلاه"))
        assertFalse(BatchInstallQueue.matchesSearchAndFilter(adhan, StoreFilter.AVAILABLE, ""))
        assertTrue(BatchInstallQueue.matchesSearchAndFilter(adhan, StoreFilter.INSTALLED, "adhan"))
        assertFalse(BatchInstallQueue.matchesSearchAndFilter(adhan, StoreFilter.TV, ""))

        assertTrue(BatchInstallQueue.matchesSearchAndFilter(tv, StoreFilter.TV, ""))
        assertTrue(BatchInstallQueue.matchesSearchAndFilter(tv, StoreFilter.AVAILABLE, "واجهة"))
        assertFalse(BatchInstallQueue.matchesSearchAndFilter(tv, StoreFilter.INSTALLED, ""))
    }

    @Test
    fun silentUpdateEligibility_requiresApi31AndMatchingInstaller() {
        assertTrue(BatchInstallQueue.shouldUseSilentUpdate(sdkInt = 31, installerPackageName = "com.sahl.hub", isUpdate = true))
        assertTrue(BatchInstallQueue.shouldUseSilentUpdate(sdkInt = 35, installerPackageName = "com.sahl.hub", isUpdate = true))
        assertFalse(BatchInstallQueue.shouldUseSilentUpdate(sdkInt = 30, installerPackageName = "com.sahl.hub", isUpdate = true))
        assertFalse(BatchInstallQueue.shouldUseSilentUpdate(sdkInt = 35, installerPackageName = "dev.imranr.obtainium", isUpdate = true))
        assertFalse(BatchInstallQueue.shouldUseSilentUpdate(sdkInt = 35, installerPackageName = null, isUpdate = true))
        assertFalse(BatchInstallQueue.shouldUseSilentUpdate(sdkInt = 35, installerPackageName = "com.sahl.hub", isUpdate = false))
    }

    @Test
    fun apkCleanupHelper_deletesTemporaryApkSafely() {
        val temp = File.createTempFile("sahlhub_test_", ".apk")
        temp.writeText("fake apk payload")
        assertTrue(temp.exists())
        assertTrue(ApkDownloaderAndInstaller.cleanupApkFile(temp))
        assertFalse(temp.exists())
        assertFalse(ApkDownloaderAndInstaller.cleanupApkFile(temp))
        assertFalse(ApkDownloaderAndInstaller.cleanupApkFile(null))
    }

    @Test
    fun cleanReleaseNotes_stripsTrailingChecksumLine() {
        val raw = "Added Batch Update Queue\nFixed Arabic search\n\n**SHA-256 (`SahlHub-v1.3.apk`):** `abcd1234`"
        val cleaned = BatchInstallQueue.cleanReleaseNotes(raw)
        assertTrue(cleaned.contains("Added Batch Update Queue"))
        assertFalse(cleaned.contains("SHA-256"))
    }

    @Test
    fun previewReleaseNotes_stripsMarkdownNoiseAndLimitsToTwoLines() {
        val raw = "## Highlights\n- **Fast** queue with `SHA-256` checks\n- Third line ignored"
        val preview = BatchInstallQueue.previewReleaseNotes(raw)
        assertTrue(preview.contains("Highlights"))
        assertTrue(preview.contains("• Fast queue with SHA-256 checks"))
        assertFalse(preview.contains("**"))
        assertFalse(preview.contains("`"))
        assertFalse(preview.contains("Third line"))
    }

    @Test
    fun markdownStripLinks_keepsDisplayTextOnly() {
        assertEquals(
            "See Sahl Hub for details",
            MarkdownFormatter.stripLinks("See [Sahl Hub](https://github.com/AliSherif1309/SahlHub) for details"),
        )
    }

    @Test
    fun relativeAge_formatsEnglishAndArabicCorrectly() {
        val now = java.time.Instant.parse("2026-12-27T12:00:00Z").toEpochMilli()
        assertEquals("Today", MarkdownFormatter.formatRelativeAge("2026-12-27T08:00:00Z", now, arabic = false))
        assertEquals("Yesterday", MarkdownFormatter.formatRelativeAge("2026-12-26T08:00:00Z", now, arabic = false))
        assertEquals("3d ago", MarkdownFormatter.formatRelativeAge("2026-12-24T08:00:00Z", now, arabic = false))
        assertEquals("2w ago", MarkdownFormatter.formatRelativeAge("2026-12-10T08:00:00Z", now, arabic = false))

        assertEquals("اليوم", MarkdownFormatter.formatRelativeAge("2026-12-27T08:00:00Z", now, arabic = true, arabicNumerals = true))
        assertEquals("أمس", MarkdownFormatter.formatRelativeAge("2026-12-26T08:00:00Z", now, arabic = true, arabicNumerals = true))
        assertEquals("منذ ٣ أيام", MarkdownFormatter.formatRelativeAge("2026-12-24T08:00:00Z", now, arabic = true, arabicNumerals = true))
    }

    @Test
    fun installQueueController_enqueuesDeduplicatesKeepsSelfLastAndCancels() {
        val ctrl = InstallQueueController(selfPackageName = "com.sahl.hub")
        val hub = CatalogApp("sahl_hub", "com.sahl.hub", "AliSherif1309/SahlHub", "Sahl Hub", "سهل هب", "", "", "system", "#0B5D4B")
        val notes = CatalogApp("sahl_notes", "com.sahl.notes", "AliSherif1309/SahlNotes", "Sahl Notes", "ملاحظات", "", "", "productivity", "#0B5D4B")
        val calc = CatalogApp("sahl_calc", "com.sahl.calc", "AliSherif1309/SahlCalc", "Sahl Calc", "حاسبة", "", "", "productivity", "#0B5D4B")

        val added = ctrl.enqueue(
            listOf(
                InstallQueueController.QueueItem(hub, sampleRelease(hub.repo), isUpdate = true),
                InstallQueueController.QueueItem(notes, sampleRelease(notes.repo), isUpdate = true),
                InstallQueueController.QueueItem(notes, sampleRelease(notes.repo), isUpdate = true), // dup
            ),
            BatchMode.UPDATE,
        )
        assertEquals(2, added)

        val first = ctrl.pollNext()
        assertEquals("com.sahl.notes", first?.app?.packageName)

        // Enqueue another app while notes is active; hub must stay last
        assertEquals(1, ctrl.enqueue(listOf(InstallQueueController.QueueItem(calc, sampleRelease(calc.repo), isUpdate = false)), BatchMode.INSTALL))
        assertTrue(ctrl.isPackageQueuedOrActive("com.sahl.calc"))

        // Cancel pending calc without stopping notes or hub
        assertTrue(ctrl.cancelPackage("com.sahl.calc"))
        assertFalse(ctrl.isPackageQueuedOrActive("com.sahl.calc"))

        ctrl.finishActive(succeeded = true)
        val second = ctrl.pollNext()
        assertEquals("com.sahl.hub", second?.app?.packageName)
        ctrl.finishActive(succeeded = false, errorMessage = "boom")

        val snap = ctrl.snapshot()
        assertFalse(snap.isRunning)
        assertEquals(1, snap.completedCount)
        assertEquals(1, snap.cancelledCount)
        assertEquals(1, snap.failedItems.size)
        assertEquals("com.sahl.hub", snap.failedItems.first().first.app.packageName)
    }

    @Test
    fun sortEntries_andStarterPacks_workAccurately() {
        val adhan = AppEntryState(
            CatalogApp("sahl_adhan", "com.sahl.adhan", "AliSherif1309/SahlAdhan", "Sahl Adhan", "سهل للأذان", "", "", "islamic", "#0B5D4B"),
            InstalledInfo("com.sahl.adhan", false),
            sampleRelease("AliSherif1309/SahlAdhan", "v1.9").copy(publishedAt = "2026-12-26T10:00:00Z", apkSizeBytes = 2_000_000),
        )
        val qibla = AppEntryState(
            CatalogApp("sahl_qibla", "com.sahl.qibla", "AliSherif1309/SahlQibla", "Sahl Qibla", "سهل للقبلة", "", "", "islamic", "#0B5D4B"),
            InstalledInfo("com.sahl.qibla", true, "1.0", 1, signatureStatus = SignatureStatus.VERIFIED_SAHL),
            sampleRelease("AliSherif1309/SahlQibla", "v1.0").copy(publishedAt = "2026-12-20T10:00:00Z", apkSizeBytes = 8_000_000),
        )

        val byRecent = BatchInstallQueue.sortEntries(listOf(qibla, adhan), SortMode.RECENT)
        assertEquals("com.sahl.adhan", byRecent.first().app.packageName)

        val bySize = BatchInstallQueue.sortEntries(listOf(adhan, qibla), SortMode.SIZE)
        assertEquals("com.sahl.qibla", bySize.first().app.packageName)

        val essentialsPack = BatchInstallQueue.STARTER_PACKS.first { it.id == "essentials" }
        val remaining = BatchInstallQueue.eligibleAppsForPack(essentialsPack, listOf(adhan, qibla), isTvDevice = false)
        assertEquals(listOf("com.sahl.adhan"), remaining.map { it.app.packageName })

        val export = BatchInstallQueue.buildInstalledSuiteExport(listOf(adhan, qibla), arabic = false)
        assertTrue(export.contains("Sahl Qibla"))
        assertFalse(export.contains("Sahl Adhan"))
    }

    @Test
    fun parseReleaseListJson_skipsDraftsAndPrereleases() {
        val listJson = """
            [
              {
                "tag_name": "v2.0-beta",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-26T10:00:00Z",
                "assets": [
                  {"name": "SahlNotes-v2.0-beta.apk", "size": 3000, "state": "uploaded", "browser_download_url": "https://github.com/AliSherif1309/SahlNotes/releases/download/v2.0-beta/SahlNotes-v2.0-beta.apk"}
                ]
              },
              {
                "tag_name": "v1.5",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-25T10:00:00Z",
                "body": "- Improved sync",
                "assets": [
                  {"name": "SahlNotes-v1.5.apk", "size": 3100, "state": "uploaded", "browser_download_url": "https://github.com/AliSherif1309/SahlNotes/releases/download/v1.5/SahlNotes-v1.5.apk"}
                ]
              },
              {
                "tag_name": "v1.4",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-10T10:00:00Z",
                "body": "- Initial",
                "assets": [
                  {"name": "SahlNotes-v1.4.apk", "size": 2900, "state": "uploaded", "browser_download_url": "https://github.com/AliSherif1309/SahlNotes/releases/download/v1.4/SahlNotes-v1.4.apk"}
                ]
              }
            ]
        """.trimIndent()
        val parsed = GitHubReleaseClient.parseReleaseListJson(
            repo = "AliSherif1309/SahlNotes",
            json = listJson,
            apkMatch = null,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertEquals(2, parsed.size)
        assertEquals("v1.5", parsed[0].tagName)
        assertEquals("v1.4", parsed[1].tagName)
    }

    @Test
    fun extractShaFromBody_multiApkMatchesExactFilenameAndDoesNotCrossMatch() {
        val armSha = "1111111111111111111111111111111111111111111111111111111111111111"
        val univSha = "2222222222222222222222222222222222222222222222222222222222222222"
        val body = """
            Release notes
            **SHA-256 (`SahlPDF-arm64-v8a-v1.130.apk`):** `$armSha`
            **SHA-256 (`SahlPDF-v1.130.apk`):** `$univSha`
        """.trimIndent()
        assertEquals(univSha, GitHubReleaseClient.extractShaFromBody(body, "SahlPDF-v1.130.apk"))
        assertEquals(armSha, GitHubReleaseClient.extractShaFromBody(body, "SahlPDF-arm64-v8a-v1.130.apk"))
        assertNull(GitHubReleaseClient.extractShaFromBody(body, "SahlPDF-x86_64-v1.130.apk"))

        val genericBody = "Improvements\n\nSHA-256: `$univSha`"
        assertEquals(univSha, GitHubReleaseClient.extractShaFromBody(genericBody, "AnyApp.apk"))
    }

    @Test
    fun mergeWebFallbackWithCache_preservesRichMetadataForSameTagOnly() {
        val cached = sampleRelease("AliSherif1309/SahlNotes", tag = "v2.0", notes = "Big release notes")
            .copy(apkSizeBytes = 7_500_000L, etag = "\"etag-v2\"", expectedSha256 = "abc123")
        val sameTagFallback = cached.copy(
            releaseName = "v2.0",
            apkSizeBytes = 0L,
            expectedSha256 = null,
            releaseNotes = "",
            publishedAt = "",
            etag = null,
        )
        val merged = GitHubReleaseClient.mergeWebFallbackWithCache(sameTagFallback, cached)
        assertEquals("Big release notes", merged.releaseNotes)
        assertEquals(7_500_000L, merged.apkSizeBytes)
        assertEquals("2026-12-25T12:00:00Z", merged.publishedAt)
        assertEquals("\"etag-v2\"", merged.etag)
        assertEquals("abc123", merged.expectedSha256)

        val newerTagFallback = sameTagFallback.copy(tagName = "v2.1", releaseName = "v2.1")
        val notMerged = GitHubReleaseClient.mergeWebFallbackWithCache(newerTagFallback, cached)
        assertEquals("", notMerged.releaseNotes)
        assertEquals(0L, notMerged.apkSizeBytes)
        assertNull(notMerged.etag)
    }

    @Test
    fun versionComparison_isSameVersionAndPatchBumpEdgeCases() {
        assertTrue(VersionComparator.isSameVersion("1.82", 82, "v1.82"))
        assertTrue(VersionComparator.isSameVersion("2.0", 6, "v2.0.0"))
        assertFalse(VersionComparator.isSameVersion("2.0", 6, "v2.0.1"))
        assertTrue(VersionComparator.isRemoteNewer("2.0", 6, "v2.0.1"))

        assertTrue(VersionComparator.isSameVersion("1.0", 82, "build-82"))
        assertFalse(VersionComparator.isSameVersion("1.0", 81, "build-82"))
        assertTrue(VersionComparator.isSameVersion("build-82", 82, "build-82"))
    }

    @Test
    fun versionComparison_numericSuffixTieBreaker() {
        assertTrue(VersionComparator.isRemoteNewer("1.3.9-48", 48, "v1.3.9-49"))
        assertFalse(VersionComparator.isRemoteNewer("1.3.9-49", 49, "v1.3.9-48"))
        assertFalse(VersionComparator.isRemoteNewer("1.3.9-49", 49, "v1.3.9-49"))
        assertTrue(VersionComparator.isSameVersion("1.3.9-49", 49, "v1.3.9-49"))
        assertFalse(VersionComparator.isSameVersion("1.3.9-48", 48, "v1.3.9-49"))
        // One with suffix and one without remain equal (avoids false update loops)
        assertFalse(VersionComparator.isRemoteNewer("1.3.9-49", 49, "v1.3.9"))
        assertTrue(VersionComparator.isSameVersion("1.3.9-49", 49, "v1.3.9"))
    }

    @Test
    fun rateLimitActive_shortCircuitsOnlyWhenExhaustedAndResetInFuture() {
        val now = 1_700_000_000L
        assertTrue(
            GitHubReleaseClient.isRateLimitActive(
                RateLimitInfo(remaining = 0, limit = 60, resetEpochSec = now + 300),
                nowEpochSec = now,
            )
        )
        assertFalse(
            GitHubReleaseClient.isRateLimitActive(
                RateLimitInfo(remaining = 0, limit = 60, resetEpochSec = now - 5),
                nowEpochSec = now,
            )
        )
        assertFalse(
            GitHubReleaseClient.isRateLimitActive(
                RateLimitInfo(remaining = 1, limit = 60, resetEpochSec = now + 300),
                nowEpochSec = now,
            )
        )
        assertFalse(
            GitHubReleaseClient.isRateLimitActive(
                RateLimitInfo(remaining = -1, limit = -1, resetEpochSec = 0L),
                nowEpochSec = now,
            )
        )
    }

    @Test
    fun urlAllowlist_blocksPercentEncodedTraversal() {
        assertFalse(
            GitHubReleaseClient.isValidAssetUrl(
                "AliSherif1309/SahlAdhan",
                "https://github.com/AliSherif1309/SahlAdhan/releases/download/%2e%2e/other.apk",
            )
        )
        assertFalse(
            GitHubReleaseClient.isValidAssetUrl(
                "AliSherif1309/SahlAdhan",
                "https://github.com/AliSherif1309/SahlAdhan/releases/download/v1%2f../other.apk",
            )
        )
        assertFalse(
            GitHubReleaseClient.isValidAssetUrl(
                "AliSherif1309/SahlAdhan",
                "https://github.com/AliSherif1309/SahlAdhan/releases/download/v1%5cother.apk",
            )
        )
    }

    @Test
    fun parseSha256Sums_supportsBareSingleLineDigest() {
        val bare = "2db95e10851a5b77fe13631e73b329dfa315dbb06e9265ea071bbbeaa2b4cb1a\n"
        assertEquals(
            "2db95e10851a5b77fe13631e73b329dfa315dbb06e9265ea071bbbeaa2b4cb1a",
            GitHubReleaseClient.parseSha256Sums(bare, "SahlAdhan-v1.82.apk"),
        )
    }

    @Test
    fun shouldClearNotification_preservesAlertDuringTransientOutage() {
        assertFalse(UpdateCheckWorker.shouldClearNotification(updatesEmpty = false, okCount = 5, errorCount = 0))
        assertFalse(UpdateCheckWorker.shouldClearNotification(updatesEmpty = true, okCount = 0, errorCount = 3))
        assertTrue(UpdateCheckWorker.shouldClearNotification(updatesEmpty = true, okCount = 1, errorCount = 2))
        assertTrue(UpdateCheckWorker.shouldClearNotification(updatesEmpty = true, okCount = 0, errorCount = 0))
    }

    @Test
    fun installQueueController_cancelAllAndClearSessionStatsBehavior() {
        val ctrl = InstallQueueController(selfPackageName = "com.sahl.hub")
        val a = CatalogApp("a", "com.sahl.a", "AliSherif1309/SahlA", "A", "أ", "", "", "system", "#0B5D4B")
        val b = CatalogApp("b", "com.sahl.b", "AliSherif1309/SahlB", "B", "ب", "", "", "system", "#0B5D4B")

        ctrl.enqueue(
            listOf(
                InstallQueueController.QueueItem(a, sampleRelease(a.repo), isUpdate = false),
                InstallQueueController.QueueItem(b, sampleRelease(b.repo), isUpdate = false),
            ),
            BatchMode.INSTALL,
        )
        ctrl.pollNext()
        ctrl.cancelAll()
        assertTrue(ctrl.isActiveCancelled())
        ctrl.clearSessionStats() // must be no-op while active
        ctrl.finishActive(succeeded = false)
        assertNull(ctrl.pollNext())

        val afterCancel = ctrl.snapshot()
        assertFalse(afterCancel.isRunning)
        assertEquals(2, afterCancel.cancelledCount)
        assertEquals(0, afterCancel.failedItems.size)

        ctrl.clearSessionStats()
        assertEquals(0, ctrl.snapshot().cancelledCount)
    }

    @Test
    fun repoDiscovery_formatRepoDisplayName() {
        assertEquals("Sahl Clock", GitHubRepoDiscovery.formatRepoDisplayName("SahlClock"))
        assertEquals("Sahl TV Launcher", GitHubRepoDiscovery.formatRepoDisplayName("SahlTV-Launcher"))
        assertEquals("Sahl", GitHubRepoDiscovery.formatRepoDisplayName("Sahl"))
    }
}
