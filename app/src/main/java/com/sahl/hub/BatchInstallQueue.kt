package com.sahl.hub

import java.time.Instant
import java.util.Locale

enum class StoreFilter {
    ALL,
    UPDATES,
    INSTALLED,
    AVAILABLE,
    TV,
}

enum class BatchMode {
    UPDATE,
    INSTALL,
}

data class BatchItemOutcome(
    val packageName: String,
    val succeeded: Boolean,
    val skippedOrCancelled: Boolean = false,
    val errorMessage: String? = null,
)

data class BatchSummary(
    val mode: BatchMode,
    val total: Int,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
    val cancelled: Boolean,
    val outcomes: List<BatchItemOutcome>,
)

data class BatchProgress(
    val mode: BatchMode,
    val currentIndex: Int, // 1-based display index
    val total: Int,
    val app: CatalogApp,
    val progress: DownloadProgress,
)

/**
 * Pure, unit-testable batch queue, filtering, search, sorting, starter packs, and silent-update
 * policy helpers for Sahl Hub v2.0.
 */
object BatchInstallQueue {

    const val SELF_PACKAGE_NAME = "com.sahl.hub"
    const val TV_PACKAGE_NAME = "com.sahl.tv"

    private val ARABIC_DIACRITICS = Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")
    private val MULTI_SPACE = Regex("\\s+")

    val STARTER_PACKS: List<StarterPack> = listOf(
        StarterPack(
            id = "essentials",
            titleEn = "Daily Essentials",
            titleAr = "الأساسيات اليومية",
            descEn = "Adhan, Qibla, Clock, Calendar, Weather & Calc",
            descAr = "الأذان والقبلة والساعة والتقويم والطقس والحاسبة",
            accentHex = "#0B5D4B",
            packageNames = listOf(
                "com.sahl.adhan",
                "com.sahl.qibla",
                "com.sahl.clock",
                "com.sahl.calendar",
                "com.sahl.weather",
                "com.sahl.calc",
            ),
        ),
        StarterPack(
            id = "productivity",
            titleEn = "Focus & Productivity",
            titleAr = "الإنتاجية والتركيز",
            descEn = "Tasks, Notes, Bookmarks, PDF & Files",
            descAr = "المهام والملاحظات والروابط وPDF والملفات",
            accentHex = "#0E6B53",
            packageNames = listOf(
                "com.sahl.tasks",
                "com.sahl.notes",
                "com.sahl.bookmarks",
                "com.aly.sahlpdf",
                "com.sahl.files",
            ),
        ),
        StarterPack(
            id = "communication",
            titleEn = "Core Phone Suite",
            titleAr = "تطبيقات التواصل",
            descEn = "Phone, Contacts & Messages",
            descAr = "الهاتف وجهات الاتصال والرسائل",
            accentHex = "#1B7A5E",
            packageNames = listOf(
                "com.sahl.phone",
                "com.sahl.contacts",
                "com.sahl.messages",
            ),
        ),
        StarterPack(
            id = "media",
            titleEn = "Media & Capture",
            titleAr = "الوسائط والتسجيل",
            descEn = "Camera, Gallery, Recorder & Voice",
            descAr = "الكاميرا والمعرض والمسجّل وفويس",
            accentHex = "#3C5A6E",
            packageNames = listOf(
                "com.sahl.camera",
                "com.sahl.gallery",
                "com.sahl.recorder",
                "com.sahl.voice",
            ),
        ),
    )

    /**
     * Returns uninstalled apps from [pack] that have a published release and are compatible.
     */
    fun eligibleAppsForPack(
        pack: StarterPack,
        entries: List<AppEntryState>,
        isTvDevice: Boolean = false,
    ): List<AppEntryState> {
        val byPkg = entries.associateBy { it.app.packageName }
        return pack.packageNames.mapNotNull { pkg ->
            val state = byPkg[pkg] ?: return@mapNotNull null
            if (!state.installed.isInstalled &&
                state.release != null &&
                state.isVisibleInList &&
                (isTvDevice || !isTvOnlyApp(state.app))
            ) {
                state
            } else {
                null
            }
        }
    }

    /**
     * Returns true for TV-only Sahl apps (e.g., Sahl TV Launcher).
     */
    fun isTvOnlyApp(app: CatalogApp): Boolean =
        app.isTv || app.packageName.equals(TV_PACKAGE_NAME, ignoreCase = true)

    /**
     * Orders apps with available updates for "Update All".
     * Always schedules Sahl Hub (`selfPackageName`) last so it never interrupts an in-progress batch.
     */
    fun orderForUpdateBatch(
        items: List<AppEntryState>,
        selfPackageName: String = SELF_PACKAGE_NAME,
        arabic: Boolean = false,
    ): List<AppEntryState> {
        val eligible = items.filter { it.hasUpdate && it.release != null }
        val others = eligible
            .filterNot { it.app.packageName == selfPackageName }
            .sortedBy { it.app.displayName(arabic).lowercase(Locale.ROOT) }
        val self = eligible.filter { it.app.packageName == selfPackageName }
        return others + self
    }

    /**
     * Returns uninstalled apps with a published release APK eligible for "Install All".
     * Excludes TV-only apps on phones/tablets (`!isTvDevice`).
     */
    fun eligibleForInstallAll(
        items: List<AppEntryState>,
        isTvDevice: Boolean = false,
        arabic: Boolean = false,
    ): List<AppEntryState> = items
        .filter { state ->
            !state.installed.isInstalled &&
                state.release != null &&
                state.isVisibleInList &&
                (isTvDevice || !isTvOnlyApp(state.app))
        }
        .sortedBy { it.app.displayName(arabic).lowercase(Locale.ROOT) }

    /**
     * Android 12+ (API 31+) allows silent updates via `USER_ACTION_NOT_REQUIRED` when the app
     * being updated was originally installed by Sahl Hub itself.
     */
    fun shouldUseSilentUpdate(
        sdkInt: Int,
        installerPackageName: String?,
        selfPackageName: String = SELF_PACKAGE_NAME,
        isUpdate: Boolean,
    ): Boolean = isUpdate && sdkInt >= 31 && installerPackageName == selfPackageName

    /**
     * Normalizes Arabic and Latin text for forgiving instant search:
     * strips tashkeel/diacritics & tatweel, unifies alef/ya/taa-marbuta/hamza variants, lowercases.
     */
    fun normalizeForSearch(input: String): String {
        if (input.isBlank()) return ""
        val stripped = ARABIC_DIACRITICS.replace(input, "")
        val sb = StringBuilder(stripped.length)
        for (ch in stripped) {
            sb.append(
                when (ch) {
                    '\u0622', '\u0623', '\u0625', '\u0671' -> '\u0627' // آ أ إ ٱ -> ا
                    '\u0649' -> '\u064A' // ى -> ي
                    '\u0629' -> '\u0647' // ة -> ه
                    '\u0624' -> '\u0648' // ؤ -> و
                    '\u0626' -> '\u064A' // ئ -> ي
                    else -> ch
                }
            )
        }
        return sb.toString().lowercase(Locale.ROOT).replace(MULTI_SPACE, " ").trim()
    }

    /**
     * Checks whether an app entry matches the selected store filter chip, category, and search query.
     */
    fun matchesSearchAndFilter(
        state: AppEntryState,
        filter: StoreFilter,
        query: String,
        category: String = "all",
    ): Boolean {
        val filterOk = when (filter) {
            StoreFilter.ALL -> true
            StoreFilter.UPDATES -> state.hasUpdate
            StoreFilter.INSTALLED -> state.installed.isInstalled
            StoreFilter.AVAILABLE -> !state.installed.isInstalled
            StoreFilter.TV -> isTvOnlyApp(state.app)
        }
        if (!filterOk) return false

        val catOk = when (category.lowercase(Locale.ROOT)) {
            "all" -> true
            "tv" -> isTvOnlyApp(state.app)
            else -> state.app.category.equals(category, ignoreCase = true)
        }
        if (!catOk) return false

        val q = normalizeForSearch(query)
        if (q.isEmpty()) return true

        val haystack = listOf(
            state.app.nameEn,
            state.app.nameAr,
            state.app.summaryEn,
            state.app.summaryAr,
            state.app.packageName,
            state.app.repo,
        ).joinToString(" ") { normalizeForSearch(it) }

        return haystack.contains(q)
    }

    /**
     * Sorts visible catalog apps by the chosen [SortMode].
     */
    fun sortEntries(
        items: List<AppEntryState>,
        mode: SortMode,
        arabic: Boolean = false,
    ): List<AppEntryState> {
        return when (mode) {
            SortMode.SMART -> items.sortedWith(
                compareByDescending<AppEntryState> { it.hasUpdate }
                    .thenByDescending { it.installed.isInstalled }
                    .thenByDescending { it.release != null }
                    .thenBy { it.app.displayName(arabic).lowercase(Locale.ROOT) }
            )
            SortMode.RECENT -> items.sortedWith(
                compareByDescending<AppEntryState> { parseEpochMs(it.release?.publishedAt) }
                    .thenBy { it.app.displayName(arabic).lowercase(Locale.ROOT) }
            )
            SortMode.NAME -> items.sortedBy { it.app.displayName(arabic).lowercase(Locale.ROOT) }
            SortMode.SIZE -> items.sortedWith(
                compareByDescending<AppEntryState> { it.release?.apkSizeBytes ?: -1L }
                    .thenBy { it.app.displayName(arabic).lowercase(Locale.ROOT) }
            )
        }
    }

    internal fun parseEpochMs(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    }

    /**
     * Formats release notes for display inside the "What's New" bottom sheet:
     * strips noisy trailing checksum lines and trims excessive blank lines.
     */
    fun cleanReleaseNotes(raw: String, maxChars: Int = 2000): String {
        if (raw.isBlank()) return ""
        val lines = raw.lineSequence()
            .filterNot { line ->
                val trimmed = line.trim().lowercase(Locale.ROOT)
                trimmed.startsWith("**sha-256") || trimmed.startsWith("sha-256:")
            }
            .map { it.trimEnd() }
            .toList()
        val cleaned = lines.joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return if (cleaned.length > maxChars) cleaned.take(maxChars).trimEnd() + "…" else cleaned
    }

    /**
     * Produces a crisp 1-2 line plain-text preview for update cards.
     */
    fun previewReleaseNotes(raw: String, maxChars: Int = 120): String {
        val cleaned = cleanReleaseNotes(raw, maxChars = 400)
        if (cleaned.isBlank()) return ""
        val lines = cleaned.lineSequence()
            .map { it.trim().removePrefix("#").removePrefix("#").removePrefix("#").trim() }
            .map { it.replace(Regex("^[-*•]\\s+"), "• ") }
            .map { it.replace("**", "").replace("`", "") }
            .filter { it.isNotBlank() }
            .take(2)
            .toList()
        val joined = lines.joinToString("  ")
        return if (joined.length > maxChars) joined.take(maxChars).trimEnd() + "…" else joined
    }

    /**
     * Builds a shareable plain-text summary of all installed Sahl apps on this device.
     */
    fun buildInstalledSuiteExport(
        items: List<AppEntryState>,
        arabic: Boolean,
    ): String {
        val installed = items
            .filter { it.installed.isInstalled }
            .sortedBy { it.app.displayName(arabic).lowercase(Locale.ROOT) }
        val header = if (arabic) {
            "تطبيقات سهل المثبّتة (${installed.size}):"
        } else {
            "Installed Sahl Suite Apps (${installed.size}):"
        }
        val lines = installed.map { s ->
            val ver = VersionComparator.formatTagDisplay(s.installed.versionName ?: "?")
            val verifiedMark = if (s.installed.signatureStatus == SignatureStatus.VERIFIED_SAHL) "✓" else "!"
            "• ${s.app.displayName(arabic)} ($ver) [$verifiedMark] — https://github.com/${s.app.repo}"
        }
        return (listOf(header) + lines).joinToString("\n")
    }

    /**
     * Sequentially executes a batch queue, continuing cleanly when an individual app fails or is
     * skipped, and stopping only if [isCancelled] returns true.
     */
    fun runSequential(
        mode: BatchMode,
        items: List<AppEntryState>,
        isCancelled: () -> Boolean,
        processOne: (indexOneBased: Int, total: Int, item: AppEntryState) -> BatchItemOutcome,
    ): BatchSummary {
        val total = items.size
        val outcomes = ArrayList<BatchItemOutcome>(total)
        var succeeded = 0
        var failed = 0
        var skipped = 0
        var cancelled = false

        for ((idx, item) in items.withIndex()) {
            if (isCancelled()) {
                cancelled = true
                skipped += total - idx
                break
            }
            val outcome = try {
                processOne(idx + 1, total, item)
            } catch (e: Exception) {
                BatchItemOutcome(
                    packageName = item.app.packageName,
                    succeeded = false,
                    errorMessage = e.message ?: "Error",
                )
            }
            outcomes.add(outcome)
            when {
                outcome.succeeded -> succeeded++
                outcome.skippedOrCancelled -> {
                    skipped++
                    if (isCancelled()) {
                        cancelled = true
                        skipped += (total - idx - 1).coerceAtLeast(0)
                        break
                    }
                }
                else -> failed++
            }
        }

        return BatchSummary(
            mode = mode,
            total = total,
            succeeded = succeeded,
            failed = failed,
            skipped = skipped,
            cancelled = cancelled,
            outcomes = outcomes,
        )
    }
}
