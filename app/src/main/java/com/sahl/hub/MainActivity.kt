package com.sahl.hub

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : SahlActivity() {

    private val networkExecutor = Executors.newFixedThreadPool(4)
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    private val refreshing = AtomicBoolean(false)
    private val batchRunning = AtomicBoolean(false)
    private val batchCancelled = AtomicBoolean(false)

    private var catalog: Catalog? = null
    private val entries = LinkedHashMap<String, AppEntryState>()
    private var activeTab = StoreFilter.ALL
    private var activeCategory = "all"
    private var searchQuery = ""
    private var pendingInstallRequest: PendingInstallAction? = null
    private var activeBatchProgress: BatchProgress? = null
    private var lastBatchSummary: BatchSummary? = null

    private sealed class PendingInstallAction {
        data class Single(val app: CatalogApp, val release: ReleaseInfo, val isUpdate: Boolean) : PendingInstallAction()
        data class Batch(val mode: BatchMode, val items: List<AppEntryState>) : PendingInstallAction()
    }

    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView
    private lateinit var heroMeta: TextView
    private lateinit var heroProgress: ProgressBar
    private lateinit var heroActionBtn: TextView
    private lateinit var batchContainer: LinearLayout
    private lateinit var tabsRow: LinearLayout
    private lateinit var categoryRow: LinearLayout
    private lateinit var listContainer: LinearLayout
    private lateinit var searchClearBtn: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        loadInitialState()
        requestNotificationPermissionIfNeeded()
        refreshAll(syncRemoteCatalog = true)
    }

    override fun onResume() {
        super.onResume()
        refreshInstalledOnly()
        val pending = pendingInstallRequest
        if (pending != null && ApkDownloaderAndInstaller.canRequestInstalls(this)) {
            pendingInstallRequest = null
            when (pending) {
                is PendingInstallAction.Single -> startDownloadAndInstall(pending.app, pending.release, pending.isUpdate)
                is PendingInstallAction.Batch -> startBatchQueue(pending.mode, pending.items)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        networkExecutor.shutdownNow()
        downloadExecutor.shutdownNow()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && SahlUi.bgChecksEnabled(this)) {
            val asked = SahlUi.prefs(this).getBoolean("asked_notif_perm", false)
            if (!asked && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                SahlUi.prefs(this).edit().putBoolean("asked_notif_perm", true).apply()
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        // Top App Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(8))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        titleCol.addView(SahlUi.label(this, getString(R.string.app_name), p, 21f, bold = true))
        titleCol.addView(SahlUi.label(this, getString(R.string.subtitle), p, 12.5f, color = p.muted))

        val refreshBtn = SahlUi.iconButton(this, R.drawable.ic_refresh, getString(R.string.refresh), p, p.green) {
            refreshAll(syncRemoteCatalog = true)
        }
        val settingsBtn = SahlUi.iconButton(this, R.drawable.ic_settings, getString(R.string.settings), p, p.ink) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        topBar.addView(logo)
        topBar.addView(titleCol)
        topBar.addView(refreshBtn)
        topBar.addView(settingsBtn)
        root.addView(topBar)

        // Main Scrollable Body
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }

        // Hero Status Card (Sahl Emerald + Gold border)
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.shape(
                if (p.dark) SahlUi.EMERALD_CARD else SahlUi.EMERALD,
                dp(20),
                dp(1),
                if (p.dark) 0x66E5BC54 else Color.TRANSPARENT,
            )
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) }
        }
        val heroHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heroTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        heroTitle = SahlUi.label(this, getString(R.string.summary_checking), p, 17f, bold = true, color = Color.WHITE)
        heroSubtitle = SahlUi.label(this, "", p, 13f, color = 0xFFD9ECE5.toInt()).apply {
            setPadding(0, dp(3), 0, 0)
        }
        heroTextCol.addView(heroTitle)
        heroTextCol.addView(heroSubtitle)

        heroActionBtn = SahlUi.pillButton(
            this,
            getString(R.string.check_now),
            primary = true,
            p = p,
            fillOverride = SahlUi.GOLD,
            compact = true,
        ) {
            refreshAll(syncRemoteCatalog = true)
        }.apply {
            setTextColor(0xFF091E18.toInt())
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) }
        }
        heroHeader.addView(heroTextCol)
        heroHeader.addView(heroActionBtn)
        heroCard.addView(heroHeader)

        heroProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(SahlUi.GOLD_BRIGHT)
            indeterminateTintList = ColorStateList.valueOf(SahlUi.GOLD_BRIGHT)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(6)).apply { topMargin = dp(10) }
            visibility = View.GONE
        }
        heroCard.addView(heroProgress)

        heroMeta = SahlUi.label(this, "", p, 11.5f, color = 0xFFB8DCD0.toInt()).apply {
            setPadding(0, dp(8), 0, 0)
        }
        heroCard.addView(heroMeta)
        content.addView(heroCard)

        // Batch Queue Banner / Live Progress / Summary Container
        batchContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        content.addView(batchContainer)

        // Search Box
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.shape(p.surface, dp(16), dp(1), p.ring)
            setPadding(dp(12), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { bottomMargin = dp(12) }
        }
        val searchIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = ColorStateList.valueOf(p.muted)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) }
        }
        val searchInput = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setHintTextColor(p.muted)
            setTextColor(p.ink)
            textSize = 14.5f
            background = null
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    searchClearBtn.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                    renderList()
                }
            })
        }
        searchClearBtn = SahlUi.iconButton(this, R.drawable.ic_close, getString(R.string.close), p, p.muted) {
            searchInput.setText("")
        }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        }
        searchBox.addView(searchIcon)
        searchBox.addView(searchInput)
        searchBox.addView(searchClearBtn)
        content.addView(searchBox)

        // Filter Tabs
        val tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabsScroll.addView(tabsRow)
        content.addView(tabsScroll)

        // Category Chips
        val catScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        categoryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        catScroll.addView(categoryRow)
        content.addView(catScroll)

        // App Cards Container
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        content.addView(listContainer)

        scroll.addView(content)
        root.addView(scroll)
        setRoot(root)
    }

    private fun loadInitialState() {
        val loaded = CatalogRepository.loadLocal(this)
        catalog = loaded
        val unionInstalled = ApkDownloaderAndInstaller.queryUnionInstalledPackages(this)
        val unionSuffix = ApkDownloaderAndInstaller.buildUnionSuffixMap(unionInstalled)
        val cachedDiscovered = GitHubRepoDiscovery.loadCached(this)
        val mergedApps = GitHubRepoDiscovery.mergeWithCatalog(loaded.apps, cachedDiscovered, unionSuffix)
        val cachedReleases = GitHubReleaseClient.loadCachedReleases(this)

        entries.clear()
        for (app in mergedApps) {
            val installed = ApkDownloaderAndInstaller.getInstalledInfo(this, app.packageName, unionInstalled)
            val cached = cachedReleases[app.repo]
            entries[app.packageName] = AppEntryState(
                app = app,
                installed = installed,
                release = cached,
                status = if (cached != null) CheckStatus.OK else CheckStatus.IDLE,
            )
        }
        renderAll()
    }

    private fun refreshInstalledOnly() {
        if (entries.isEmpty()) return
        val unionInstalled = ApkDownloaderAndInstaller.queryUnionInstalledPackages(this)
        for ((pkg, state) in entries) {
            val installed = ApkDownloaderAndInstaller.getInstalledInfo(this, pkg, unionInstalled)
            entries[pkg] = state.copy(installed = installed)
        }
        renderAll()
    }

    private fun refreshAll(syncRemoteCatalog: Boolean) {
        if (!refreshing.compareAndSet(false, true)) return
        heroProgress.visibility = View.VISIBLE
        heroTitle.text = getString(R.string.summary_checking)

        networkExecutor.execute {
            val activeCatalog = if (syncRemoteCatalog) {
                CatalogRepository.syncRemote(this)
            } else {
                catalog ?: CatalogRepository.loadLocal(this)
            }
            val unionInstalled = ApkDownloaderAndInstaller.queryUnionInstalledPackages(this)
            val unionSuffix = ApkDownloaderAndInstaller.buildUnionSuffixMap(unionInstalled)
            val discoveredRepos = GitHubRepoDiscovery.syncDiscoveredRepos(this).repos
            val mergedApps = GitHubRepoDiscovery.mergeWithCatalog(activeCatalog.apps, discoveredRepos, unionSuffix)
            val cachedMap = GitHubReleaseClient.loadCachedReleases(this).toMutableMap()

            runOnUiThread {
                catalog = activeCatalog
                for (app in mergedApps) {
                    val existing = entries[app.packageName]
                    val installed = ApkDownloaderAndInstaller.getInstalledInfo(this, app.packageName, unionInstalled)
                    entries[app.packageName] = AppEntryState(
                        app = app,
                        installed = installed,
                        release = existing?.release ?: cachedMap[app.repo],
                        status = CheckStatus.CHECKING,
                        downloadProgress = existing?.downloadProgress,
                    )
                }
                renderAll()
            }

            val latch = CountDownLatch(mergedApps.size)
            for (app in mergedApps) {
                networkExecutor.execute {
                    try {
                        val existingCache = synchronized(cachedMap) { cachedMap[app.repo] }
                        val outcome = GitHubReleaseClient.fetchLatestRelease(this, app, existingCache)
                        if (outcome.release != null) {
                            synchronized(cachedMap) { cachedMap[app.repo] = outcome.release }
                        }
                        runOnUiThread {
                            val cur = entries[app.packageName] ?: return@runOnUiThread
                            entries[app.packageName] = cur.copy(
                                release = outcome.release,
                                status = outcome.status,
                                errorMessage = outcome.error,
                            )
                            renderHero()
                            renderBatchArea()
                            renderTabs()
                            renderList()
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }

            runCatching { latch.await() }
            GitHubReleaseClient.saveCachedReleases(this, cachedMap)
            SahlUi.setLastCheckMs(this, System.currentTimeMillis())

            runOnUiThread {
                refreshing.set(false)
                heroProgress.visibility = View.GONE
                renderAll()
            }
        }
    }

    private fun visibleEntries(): List<AppEntryState> =
        entries.values.filter { it.isVisibleInList }

    private fun renderAll() {
        renderHero()
        renderBatchArea()
        renderTabs()
        renderCategories()
        renderList()
    }

    private fun renderBatchArea() {
        batchContainer.removeAllViews()
        val arabic = SahlUi.isArabic(this)

        // 1. Live Queue Progress Card
        val progress = activeBatchProgress
        if (progress != null) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.shape(
                    if (p.dark) SahlUi.EMERALD_CARD else SahlUi.EMERALD,
                    dp(18),
                    dp(1),
                    SahlUi.GOLD,
                )
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            }
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(10) }
            }
            val titleFmt = if (progress.mode == BatchMode.UPDATE) {
                R.string.batch_updating_progress
            } else {
                R.string.batch_installing_progress
            }
            val titleText = NumeralFormatter.format(
                this,
                getString(titleFmt, progress.currentIndex, progress.total, progress.app.displayName(arabic)),
            )
            textCol.addView(SahlUi.label(this, titleText, p, 14f, bold = true, color = Color.WHITE))

            val phaseText = when {
                batchCancelled.get() -> getString(R.string.batch_cancelling)
                progress.percent == -1 -> getString(R.string.batch_phase_verifying)
                progress.percent == -2 -> getString(R.string.batch_phase_installing)
                else -> NumeralFormatter.format(this, getString(R.string.downloading, progress.percent.coerceIn(0, 100)))
            }
            textCol.addView(SahlUi.label(this, phaseText, p, 12f, color = 0xFFD9ECE5.toInt()).apply {
                setPadding(0, dp(3), 0, 0)
            })
            topRow.addView(textCol)

            val cancelBtn = SahlUi.pillButton(
                this,
                getString(R.string.cancel),
                primary = false,
                p = p,
                compact = true,
            ) {
                batchCancelled.set(true)
                renderBatchArea()
            }.apply {
                setTextColor(SahlUi.GOLD_BRIGHT)
                background = SahlUi.ripple(
                    SahlUi.shape(Color.TRANSPARENT, dp(18), dp(1), 0x99E5BC54.toInt()),
                    SahlUi.GOLD,
                    dp(18),
                )
            }
            topRow.addView(cancelBtn)
            card.addView(topRow)

            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = progress.percent < 0
                if (progress.percent >= 0) this.progress = progress.percent
                progressTintList = ColorStateList.valueOf(SahlUi.GOLD_BRIGHT)
                indeterminateTintList = ColorStateList.valueOf(SahlUi.GOLD_BRIGHT)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(7)).apply { topMargin = dp(10) }
            }
            card.addView(bar)
            batchContainer.addView(card)
            return
        }

        // 2. Brief Completion Summary Banner
        val summary = lastBatchSummary
        if (summary != null) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = SahlUi.shape(p.greenSoft, dp(16), dp(1), if (summary.failed > 0 || summary.cancelled) p.gold else p.green)
                setPadding(dp(14), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            }
            val headline = if (summary.cancelled) {
                getString(R.string.batch_summary_cancelled, summary.succeeded)
            } else if (summary.mode == BatchMode.UPDATE) {
                getString(R.string.batch_summary_updated, summary.succeeded, summary.total)
            } else {
                getString(R.string.batch_summary_installed, summary.succeeded, summary.total)
            }
            textCol.addView(SahlUi.label(this, NumeralFormatter.format(this, headline), p, 13.5f, bold = true, color = p.green))
            val issues = summary.failed + summary.skipped
            if (issues > 0 && !summary.cancelled) {
                textCol.addView(SahlUi.label(
                    this,
                    NumeralFormatter.format(this, getString(R.string.batch_summary_with_issues, summary.succeeded, issues)),
                    p,
                    12f,
                    color = p.muted,
                ))
            }
            card.addView(textCol)
            card.addView(SahlUi.pillButton(this, getString(R.string.dismiss), primary = false, p = p, compact = true) {
                lastBatchSummary = null
                renderBatchArea()
            })
            batchContainer.addView(card)
        }

        val visible = visibleEntries()
        val updatable = BatchInstallQueue.orderForUpdateBatch(visible, packageName, arabic)
        val isTv = ApkDownloaderAndInstaller.isTvDevice(this)
        val installable = BatchInstallQueue.eligibleForInstallAll(visible, isTvDevice = isTv, arabic = arabic)

        // 3. Sleek Sahl Gold "Update All" Banner (2+ available updates)
        if (updatable.size >= 2) {
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = SahlUi.ripple(
                    SahlUi.shape(SahlUi.GOLD, dp(18)),
                    SahlUi.EMERALD_DEEP,
                    dp(18),
                )
                setPadding(dp(16), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
                isClickable = true
                isFocusable = true
                setOnClickListener { requestBatchOrPermission(BatchMode.UPDATE, updatable) }
            }
            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ic_download)
                imageTintList = ColorStateList.valueOf(SahlUi.EMERALD_DEEP)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            }
            col.addView(SahlUi.label(
                this,
                NumeralFormatter.format(this, getString(R.string.update_all_count, updatable.size)),
                p,
                15f,
                bold = true,
                color = SahlUi.EMERALD_DEEP,
            ))
            col.addView(SahlUi.label(
                this,
                getString(R.string.update_all_sub),
                p,
                11.5f,
                color = 0xFF1F3E34.toInt(),
            ))
            banner.addView(icon)
            banner.addView(col)
            batchContainer.addView(banner)
        }

        // 4. Secondary "Install All" Pill (2+ compatible uninstalled apps)
        if (installable.size >= 2) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
            }
            val pill = SahlUi.pillButton(
                this,
                NumeralFormatter.format(this, getString(R.string.install_all_count, installable.size)),
                primary = false,
                p = p,
                compact = true,
            ) {
                showInstallAllSheet(installable)
            }.apply {
                setTextColor(if (p.dark) SahlUi.GOLD_BRIGHT else p.green)
                background = SahlUi.ripple(
                    SahlUi.shape(p.surface, dp(18), dp(1), if (p.dark) 0x66E5BC54 else p.ring),
                    p.gold,
                    dp(18),
                )
            }
            row.addView(pill)
            batchContainer.addView(row)
        }
    }

    private fun renderHero() {
        val visible = visibleEntries()
        val installedCount = visible.count { it.installed.isInstalled }
        val updateCount = visible.count { it.hasUpdate }

        if (refreshing.get()) {
            heroTitle.text = getString(R.string.summary_checking)
        } else if (updateCount > 0) {
            heroTitle.text = NumeralFormatter.format(this, getString(R.string.summary_updates_ready, updateCount))
        } else {
            heroTitle.text = NumeralFormatter.format(this, getString(R.string.summary_all_up_to_date, installedCount))
        }

        heroSubtitle.text = NumeralFormatter.format(
            this,
            getString(R.string.summary_installed_count, installedCount, visible.size),
        )

        val lastChecked = SahlUi.formatTimestamp(this, SahlUi.lastCheckMs(this))
        val sourceText = if (catalog?.fromRemote == true) {
            getString(R.string.catalog_source_remote)
        } else {
            getString(R.string.catalog_source_bundled)
        }
        heroMeta.text = "${getString(R.string.last_checked, lastChecked)} · $sourceText"
    }

    private fun renderTabs() {
        tabsRow.removeAllViews()
        val visible = visibleEntries()
        val updatesCount = visible.count { it.hasUpdate }
        val installedCount = visible.count { it.installed.isInstalled }
        val availableCount = visible.count { !it.installed.isInstalled }
        val tvCount = visible.count { BatchInstallQueue.isTvOnlyApp(it.app) }

        val tabs = listOf(
            StoreFilter.ALL to "${getString(R.string.filter_all)} (${NumeralFormatter.formatInt(this, visible.size)})",
            StoreFilter.UPDATES to "${getString(R.string.filter_updates)} (${NumeralFormatter.formatInt(this, updatesCount)})",
            StoreFilter.INSTALLED to "${getString(R.string.filter_installed)} (${NumeralFormatter.formatInt(this, installedCount)})",
            StoreFilter.AVAILABLE to "${getString(R.string.filter_available)} (${NumeralFormatter.formatInt(this, availableCount)})",
            StoreFilter.TV to "${getString(R.string.filter_tv)} (${NumeralFormatter.formatInt(this, tvCount)})",
        )
        for ((tab, title) in tabs) {
            val chip = SahlUi.chip(this, title, p, selected = activeTab == tab) {
                activeTab = tab
                renderTabs()
                renderList()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) }
            }
            tabsRow.addView(chip)
        }
    }

    private fun renderCategories() {
        categoryRow.removeAllViews()
        val cats = listOf(
            "all" to getString(R.string.cat_all),
            "islamic" to getString(R.string.cat_islamic),
            "communication" to getString(R.string.cat_communication),
            "productivity" to getString(R.string.cat_productivity),
            "media" to getString(R.string.cat_media),
            "system" to getString(R.string.cat_system),
        )
        for ((key, title) in cats) {
            val selected = activeCategory == key
            val pill = TextView(this).apply {
                text = title
                textSize = 12f
                typeface = SahlUi.thmanyah(context, bold = selected)
                    ?: Typeface.create(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) p.green else p.muted)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = SahlUi.ripple(
                    SahlUi.shape(if (selected) p.greenSoft else Color.TRANSPARENT, dp(14), dp(1), if (selected) p.green else p.ring),
                    p.green,
                    dp(14),
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    activeCategory = key
                    renderCategories()
                    renderList()
                }
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) }
            }
            categoryRow.addView(pill)
        }
    }

    private fun renderList() {
        listContainer.removeAllViews()
        val arabic = SahlUi.isArabic(this)

        val filtered = visibleEntries().filter { s ->
            BatchInstallQueue.matchesSearchAndFilter(
                state = s,
                filter = activeTab,
                query = searchQuery,
                category = activeCategory,
            )
        }.sortedWith(
            compareByDescending<AppEntryState> { it.hasUpdate }
                .thenByDescending { it.installed.isInstalled }
                .thenByDescending { it.release != null }
                .thenBy { it.app.displayName(arabic).lowercase() }
        )

        if (filtered.isEmpty()) {
            val msg = when {
                searchQuery.isNotEmpty() -> getString(R.string.empty_search)
                activeTab == StoreFilter.UPDATES -> getString(R.string.empty_updates)
                activeTab == StoreFilter.INSTALLED -> getString(R.string.empty_installed)
                activeTab == StoreFilter.TV -> getString(R.string.empty_tv)
                else -> getString(R.string.empty_search)
            }
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = SahlUi.shape(p.surface, dp(18), dp(1), p.ring)
                setPadding(dp(24), dp(36), dp(24), dp(36))
                addView(SahlUi.label(context, msg, p, 14.5f, color = p.muted).apply {
                    gravity = Gravity.CENTER
                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                })
            }
            listContainer.addView(emptyBox)
            return
        }

        for (item in filtered) {
            listContainer.addView(buildAppCard(item, arabic))
        }
    }

    private fun buildAppCard(state: AppEntryState, arabic: Boolean): View {
        val app = state.app
        val rel = state.release
        val accent = SahlUi.parseColor(app.accent, p.green)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.ripple(
                SahlUi.shape(p.surface, dp(18), dp(1), if (state.hasUpdate) p.gold else p.ring),
                p.green,
                dp(18),
            )
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
            isClickable = true
            isFocusable = true
            setOnClickListener { showAppDetailDialog(state) }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        topRow.addView(buildAppIconView(app, state.installed.isInstalled, accent, arabic))

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12); marginEnd = dp(8) }
        }

        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(SahlUi.label(this, app.displayName(arabic), p, 15.5f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (app.isTv) {
            nameRow.addView(SahlUi.badge(this, getString(R.string.tv_badge), p.surfaceAlt, p.muted, p.ring).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }
            })
        } else if (app.autoDiscovered) {
            nameRow.addView(SahlUi.badge(this, getString(R.string.badge_discovered), p.greenSoft, p.green).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }
            })
        }
        infoCol.addView(nameRow)

        infoCol.addView(SahlUi.label(this, app.displaySummary(arabic), p, 12.5f, color = p.muted).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        })
        topRow.addView(infoCol)
        topRow.addView(buildCardActionButton(state))
        card.addView(topRow)

        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }

        val versionText = when {
            state.hasUpdate && rel != null -> NumeralFormatter.format(
                this,
                getString(
                    R.string.version_pair,
                    VersionComparator.formatTagDisplay(state.installed.versionName ?: "?"),
                    VersionComparator.formatTagDisplay(rel.tagName),
                ),
            )
            state.installed.isInstalled -> NumeralFormatter.format(
                this,
                getString(
                    R.string.version_installed,
                    VersionComparator.formatTagDisplay(state.installed.versionName ?: "?"),
                ),
            )
            rel != null -> NumeralFormatter.format(
                this,
                getString(
                    R.string.version_latest,
                    VersionComparator.formatTagDisplay(rel.tagName),
                ),
            )
            state.status == CheckStatus.CHECKING -> getString(R.string.status_checking)
            state.status == CheckStatus.NO_RELEASE -> getString(R.string.status_no_release)
            state.status == CheckStatus.ERROR -> getString(R.string.status_no_release)
            else -> ""
        }

        if (versionText.isNotEmpty()) {
            val (badgeBg, badgeFg) = when {
                state.hasUpdate -> p.goldSoft to p.goldInk
                state.isUpToDate -> p.greenSoft to p.green
                else -> p.surfaceAlt to p.muted
            }
            metaRow.addView(SahlUi.badge(this, versionText, badgeBg, badgeFg))
        }

        if (rel != null) {
            val sizeStr = SahlUi.formatSize(this, rel.apkSizeBytes)
            if (sizeStr.isNotEmpty()) {
                metaRow.addView(SahlUi.label(this, sizeStr, p, 11.5f, color = p.muted).apply {
                    layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) }
                })
            }

            val hasSha = !rel.expectedSha256.isNullOrBlank()
            val shield = ImageView(this).apply {
                setImageResource(R.drawable.ic_verified)
                imageTintList = ColorStateList.valueOf(if (hasSha) p.green else p.muted)
                contentDescription = getString(if (hasSha) R.string.sha_present_badge else R.string.sha_missing_badge)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(8) }
            }
            metaRow.addView(shield)
            metaRow.addView(SahlUi.label(
                this,
                getString(if (hasSha) R.string.badge_sha_verified else R.string.badge_key_verified),
                p,
                11f,
                bold = hasSha,
                color = if (hasSha) p.green else p.muted,
            ).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(3) }
            })
        }

        card.addView(metaRow)

        val progress = state.downloadProgress
        if (progress != null) {
            val progWrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            val labelText = if (progress < 0) {
                getString(R.string.verifying)
            } else {
                NumeralFormatter.format(this, getString(R.string.downloading, progress))
            }
            progWrap.addView(SahlUi.label(this, labelText, p, 12f, bold = true, color = p.green))
            progWrap.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = progress < 0
                if (progress >= 0) this.progress = progress
                progressTintList = ColorStateList.valueOf(p.green)
                indeterminateTintList = ColorStateList.valueOf(p.gold)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(8)).apply { topMargin = dp(4) }
            })
            card.addView(progWrap)
        }

        return card
    }

    private fun buildAppIconView(app: CatalogApp, installed: Boolean, accent: Int, arabic: Boolean): View {
        val size = dp(48)
        if (installed) {
            val drawable: Drawable? = runCatching { packageManager.getApplicationIcon(app.packageName) }.getOrNull()
            if (drawable != null) {
                return ImageView(this).apply {
                    setImageDrawable(drawable)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(size, size)
                }
            }
        }
        val initial = app.displayName(arabic)
            .removePrefix("Sahl ")
            .removePrefix("سهل ")
            .trim()
            .take(2)
            .uppercase()
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = SahlUi.shape(accent, dp(14), dp(1), 0x55E5BC54)
            addView(TextView(context).apply {
                text = initial
                textSize = 15f
                typeface = SahlUi.thmanyah(context, bold = true) ?: Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            })
        }
    }

    private fun buildCardActionButton(state: AppEntryState): View {
        if (state.downloadProgress != null) {
            return ProgressBar(this).apply {
                indeterminateTintList = ColorStateList.valueOf(p.green)
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            }
        }
        val rel = state.release
        return when {
            state.hasUpdate && rel != null -> {
                SahlUi.pillButton(
                    this,
                    getString(R.string.update),
                    primary = true,
                    p = p,
                    fillOverride = SahlUi.GOLD,
                    compact = true,
                ) {
                    requestSingleOrPermission(state.app, rel, isUpdate = true)
                }.apply { setTextColor(0xFF091E18.toInt()) }
            }
            !state.installed.isInstalled && rel != null -> {
                SahlUi.pillButton(
                    this,
                    getString(R.string.install),
                    primary = true,
                    p = p,
                    compact = true,
                ) {
                    requestSingleOrPermission(state.app, rel, isUpdate = false)
                }
            }
            state.installed.isInstalled && state.installed.canLaunch && state.app.packageName != packageName -> {
                SahlUi.pillButton(
                    this,
                    getString(R.string.open_app),
                    primary = false,
                    p = p,
                    compact = true,
                ) {
                    ApkDownloaderAndInstaller.launchApp(this, state.app.packageName)
                }
            }
            else -> {
                SahlUi.badge(
                    this,
                    if (state.installed.isInstalled) getString(R.string.status_up_to_date) else getString(R.string.status_no_release),
                    p.surfaceAlt,
                    p.muted,
                )
            }
        }
    }

    private fun showAppDetailDialog(state: AppEntryState) {
        val arabic = SahlUi.isArabic(this)
        val app = state.app
        val rel = state.release
        val accent = SahlUi.parseColor(app.accent, p.green)

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: android.app.Dialog

        // Header: icon + app name + category badge
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        header.addView(buildAppIconView(app, state.installed.isInstalled, accent, arabic))
        val nameCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
        }
        nameCol.addView(SahlUi.label(this, app.displayName(arabic), p, 19f, bold = true))
        val catLabel = when (app.category.lowercase()) {
            "islamic" -> getString(R.string.cat_islamic)
            "communication" -> getString(R.string.cat_communication)
            "productivity" -> getString(R.string.cat_productivity)
            "media" -> getString(R.string.cat_media)
            "system" -> getString(R.string.cat_system)
            else -> app.category
        }
        val badgesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        badgesRow.addView(SahlUi.badge(this, catLabel, p.greenSoft, p.green))
        if (BatchInstallQueue.isTvOnlyApp(app)) {
            badgesRow.addView(SahlUi.badge(this, getString(R.string.tv_badge), p.surfaceAlt, p.muted, p.ring).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }
            })
        }
        nameCol.addView(badgesRow)
        header.addView(nameCol)
        body.addView(header)

        body.addView(SahlUi.label(this, app.displaySummary(arabic), p, 13.5f, color = p.muted).apply {
            setPadding(0, 0, 0, dp(12))
        })

        // Version / Size / Date summary strip
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) }
        }
        fun statCell(title: String, value: String): View = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            addView(SahlUi.label(context, title, p, 10.5f, color = p.muted))
            addView(SahlUi.label(context, value, p, 12.5f, bold = true, color = p.ink).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        val versionValue = when {
            state.hasUpdate && rel != null -> NumeralFormatter.format(
                this,
                "${VersionComparator.formatTagDisplay(state.installed.versionName ?: "?")} → ${VersionComparator.formatTagDisplay(rel.tagName)}",
            )
            state.installed.isInstalled -> NumeralFormatter.format(
                this,
                VersionComparator.formatTagDisplay(state.installed.versionName ?: "?"),
            )
            rel != null -> NumeralFormatter.format(this, VersionComparator.formatTagDisplay(rel.tagName))
            else -> getString(R.string.details_not_installed)
        }
        strip.addView(statCell(getString(R.string.details_version_label), versionValue))
        strip.addView(statCell(
            getString(R.string.details_size_label),
            rel?.let { SahlUi.formatSize(this, it.apkSizeBytes) }.orEmpty().ifBlank { "—" },
        ))
        strip.addView(statCell(
            getString(R.string.details_published),
            rel?.let { SahlUi.formatIsoDate(this, it.publishedAt) }.orEmpty().ifBlank { "—" },
        ))
        body.addView(strip)

        // Primary CTA Row (Update/Install + Open)
        val primaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
        if (state.installed.isInstalled && state.installed.canLaunch && app.packageName != packageName) {
            primaryRow.addView(SahlUi.pillButton(this, getString(R.string.open_app), primary = false, p = p) {
                dialog.dismiss()
                ApkDownloaderAndInstaller.launchApp(this, app.packageName)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (rel != null) marginEnd = dp(8)
                }
            })
        }
        if (rel != null) {
            val primaryLabel = when {
                state.hasUpdate -> getString(R.string.update)
                state.installed.isInstalled -> getString(R.string.reinstall)
                else -> getString(R.string.install)
            }
            primaryRow.addView(SahlUi.pillButton(
                this,
                primaryLabel,
                primary = true,
                p = p,
                fillOverride = SahlUi.GOLD,
            ) {
                dialog.dismiss()
                requestSingleOrPermission(app, rel, isUpdate = state.installed.isInstalled)
            }.apply {
                setTextColor(SahlUi.EMERALD_DEEP)
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.3f)
            })
        }
        if (primaryRow.childCount > 0) {
            body.addView(primaryRow)
        }

        // Quick Actions Row: Share, App Info, GitHub
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) }
        }
        fun quickAction(iconRes: Int, label: String, onClick: () -> Unit): View = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SahlUi.ripple(SahlUi.shape(p.surfaceAlt, dp(12), dp(1), p.ring), p.green, dp(12))
            setPadding(dp(10), dp(9), dp(10), dp(9))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(p.ink)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(5) }
            })
            addView(SahlUi.label(context, label, p, 11.5f, bold = true, color = p.ink).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        val shareUrl = rel?.pageUrl?.ifBlank { null } ?: "https://github.com/${app.repo}/releases"
        quickRow.addView(quickAction(R.drawable.ic_share, getString(R.string.action_share)) {
            val text = getString(R.string.share_app_text, app.displayName(arabic), shareUrl)
            val intent = ApkDownloaderAndInstaller.buildShareAppIntent(app.displayName(arabic), shareUrl, text)
            runCatching { startActivity(Intent.createChooser(intent, getString(R.string.action_share))) }
        })
        if (state.installed.isInstalled) {
            quickRow.addView(quickAction(R.drawable.ic_info, getString(R.string.action_app_info)) {
                ApkDownloaderAndInstaller.openAppInfoSettings(this, app.packageName)
            })
        }
        quickRow.addView(quickAction(R.drawable.ic_open, getString(R.string.action_github)) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(shareUrl))) }
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        })
        body.addView(quickRow)

        // What's New section
        if (rel != null) {
            body.addView(SahlUi.label(this, getString(R.string.whats_new), p, 14f, bold = true, color = p.goldInk).apply {
                setPadding(0, dp(2), 0, dp(6))
            })
            val notesText = BatchInstallQueue.cleanReleaseNotes(rel.releaseNotes)
                .ifBlank { getString(R.string.details_no_notes) }
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
                addView(SahlUi.label(context, notesText, p, 13f, color = p.ink))
            })
        }

        // Verification & Details box
        val techBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        techBox.addView(SahlUi.label(this, getString(R.string.details_tech_title), p, 12f, bold = true, color = p.muted).apply {
            setPadding(0, 0, 0, dp(4))
        })
        fun techRow(label: String, value: String, mono: Boolean = false, copyable: Boolean = false) {
            techBox.addView(SahlUi.label(this, label, p, 11f, bold = true, color = p.muted).apply {
                setPadding(0, dp(5), 0, dp(1))
            })
            techBox.addView(SahlUi.label(this, value, p, if (mono) 11f else 12.5f, color = p.ink).apply {
                if (mono) typeface = Typeface.MONOSPACE
                if (copyable) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(label, value))
                        Toast.makeText(context, getString(R.string.copied), Toast.LENGTH_SHORT).show()
                    }
                }
            })
        }
        techRow(getString(R.string.details_package), app.packageName, mono = true, copyable = true)
        techRow(getString(R.string.details_repo), app.repo, mono = true)
        if (rel != null) {
            techRow(
                getString(R.string.details_sha256),
                rel.expectedSha256 ?: getString(R.string.details_sha256_none),
                mono = rel.expectedSha256 != null,
                copyable = rel.expectedSha256 != null,
            )
            techRow(
                getString(R.string.details_signing),
                CatalogRepository.PINNED_SIGNING_CERT_SHA256,
                mono = true,
                copyable = true,
            )
        }
        body.addView(techBox)

        dialog = SahlUi.bottomSheetDialog(this, p, body)
        dialog.show()
    }

    private fun showInstallAllSheet(eligible: List<AppEntryState>) {
        val arabic = SahlUi.isArabic(this)
        val selected = eligible.map { it.app.packageName }.toMutableSet()
        val checkboxes = mutableListOf<Pair<String, SahlUi.CustomCheckbox>>()

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: android.app.Dialog
        lateinit var startBtn: TextView

        fun updateStartButton() {
            val count = selected.size
            startBtn.text = NumeralFormatter.format(this, getString(R.string.install_selected_count, count))
            startBtn.isEnabled = count > 0
            startBtn.alpha = if (count > 0) 1f else 0.45f
        }

        body.addView(SahlUi.label(this, getString(R.string.install_all_title), p, 19f, bold = true))
        body.addView(SahlUi.label(this, getString(R.string.install_all_sub), p, 13f, color = p.muted).apply {
            setPadding(0, dp(4), 0, dp(10))
        })

        // Select All / Clear pills
        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        toggleRow.addView(SahlUi.pillButton(this, getString(R.string.select_all), primary = false, p = p, compact = true) {
            for ((pkg, cb) in checkboxes) {
                selected.add(pkg)
                cb.setChecked(true, notify = false)
            }
            updateStartButton()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) }
        })
        toggleRow.addView(SahlUi.pillButton(this, getString(R.string.select_none), primary = false, p = p, compact = true) {
            selected.clear()
            for ((_, cb) in checkboxes) {
                cb.setChecked(false, notify = false)
            }
            updateStartButton()
        })
        body.addView(toggleRow)

        val listWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.shape(p.surfaceAlt, dp(16), dp(1), p.ring)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        eligible.forEachIndexed { idx, state ->
            val pkg = state.app.packageName
            val cb = SahlUi.CustomCheckbox(this, p, initial = true) { checked ->
                if (checked) selected.add(pkg) else selected.remove(pkg)
                updateStartButton()
            }
            checkboxes.add(pkg to cb)

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = SahlUi.ripple(null, p.green, dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { cb.setChecked(!cb.checked, notify = true) }
            }
            row.addView(cb)
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12); marginEnd = dp(8) }
            }
            col.addView(SahlUi.label(this, state.app.displayName(arabic), p, 14.5f, bold = true))
            val meta = listOfNotNull(
                state.release?.let { VersionComparator.formatTagDisplay(it.tagName) },
                state.release?.let { SahlUi.formatSize(this, it.apkSizeBytes) }?.ifBlank { null },
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                col.addView(SahlUi.label(this, NumeralFormatter.format(this, meta), p, 11.5f, color = p.muted))
            }
            row.addView(col)
            listWrap.addView(row)
            if (idx < eligible.lastIndex) {
                listWrap.addView(View(this).apply {
                    setBackgroundColor(p.ring)
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
                        marginStart = dp(12)
                        marginEnd = dp(12)
                    }
                })
            }
        }
        body.addView(listWrap)

        startBtn = SahlUi.pillButton(
            this,
            "",
            primary = true,
            p = p,
            fillOverride = SahlUi.GOLD,
        ) {
            val chosen = eligible.filter { it.app.packageName in selected }
            if (chosen.isNotEmpty()) {
                dialog.dismiss()
                requestBatchOrPermission(BatchMode.INSTALL, chosen)
            }
        }.apply {
            setTextColor(SahlUi.EMERALD_DEEP)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) }
        }
        updateStartButton()
        body.addView(startBtn)

        dialog = SahlUi.bottomSheetDialog(this, p, body)
        dialog.show()
    }

    private fun showInstallPermissionSheet(pending: PendingInstallAction) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: android.app.Dialog

        body.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_verified)
            imageTintList = ColorStateList.valueOf(SahlUi.GOLD)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(10) }
        })
        body.addView(SahlUi.label(this, getString(R.string.perm_install_title), p, 19f, bold = true))
        body.addView(SahlUi.label(this, getString(R.string.perm_install_body), p, 13.5f, color = p.muted).apply {
            setPadding(0, dp(6), 0, dp(18))
        })

        body.addView(SahlUi.pillButton(
            this,
            getString(R.string.perm_install_grant),
            primary = true,
            p = p,
            fillOverride = SahlUi.GOLD,
        ) {
            dialog.dismiss()
            pendingInstallRequest = pending
            ApkDownloaderAndInstaller.openInstallPermissionSettings(this)
        }.apply {
            setTextColor(SahlUi.EMERALD_DEEP)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        })
        body.addView(SahlUi.pillButton(this, getString(R.string.perm_install_later), primary = false, p = p) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        })

        dialog = SahlUi.bottomSheetDialog(this, p, body)
        dialog.show()
    }

    private fun requestSingleOrPermission(app: CatalogApp, release: ReleaseInfo, isUpdate: Boolean) {
        if (!ApkDownloaderAndInstaller.canRequestInstalls(this)) {
            showInstallPermissionSheet(PendingInstallAction.Single(app, release, isUpdate))
            return
        }
        startDownloadAndInstall(app, release, isUpdate)
    }

    private fun requestBatchOrPermission(mode: BatchMode, items: List<AppEntryState>) {
        if (items.isEmpty()) return
        if (!ApkDownloaderAndInstaller.canRequestInstalls(this)) {
            showInstallPermissionSheet(PendingInstallAction.Batch(mode, items))
            return
        }
        startBatchQueue(mode, items)
    }

    private fun startDownloadAndInstall(app: CatalogApp, release: ReleaseInfo, isUpdate: Boolean) {
        val current = entries[app.packageName] ?: return
        if (current.downloadProgress != null || batchRunning.get()) return

        val strictSha = SahlUi.strictShaRequired(this)
        entries[app.packageName] = current.copy(downloadProgress = 0)
        renderList()

        downloadExecutor.execute {
            val result = ApkDownloaderAndInstaller.downloadAndVerify(
                context = this,
                app = app,
                release = release,
                strictShaRequired = strictSha,
                onProgress = { pct ->
                    runOnUiThread {
                        val cur = entries[app.packageName] ?: return@runOnUiThread
                        entries[app.packageName] = cur.copy(downloadProgress = pct)
                        renderList()
                    }
                },
            )

            if (!result.success || result.apkFile == null) {
                ApkDownloaderAndInstaller.cleanupApkForApp(this, app.id)
                runOnUiThread {
                    entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = null) }
                    renderList()
                    val errText = verifyErrorText(result.error)
                    Toast.makeText(this, errText, Toast.LENGTH_LONG).show()
                }
                return@execute
            }

            runOnUiThread {
                entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = null) }
                renderList()
                val msg = if (result.shaVerified) {
                    getString(R.string.verified_sha_and_sig)
                } else {
                    getString(R.string.verified_sig_only)
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }

            val installRes = ApkDownloaderAndInstaller.installViaPackageInstallerBlocking(
                activity = this,
                app = app,
                apkFile = result.apkFile,
                isUpdate = isUpdate,
            )
            // Always ensure temporary APK is gone after session resolves
            ApkDownloaderAndInstaller.cleanupApkFile(result.apkFile)

            runOnUiThread {
                refreshInstalledOnly()
                if (installRes is ApkDownloaderAndInstaller.SessionInstallResult.Failed && !installRes.message.isNullOrBlank()) {
                    Toast.makeText(this, installRes.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun startBatchQueue(mode: BatchMode, items: List<AppEntryState>) {
        if (!batchRunning.compareAndSet(false, true)) return
        batchCancelled.set(false)
        lastBatchSummary = null
        val strictSha = SahlUi.strictShaRequired(this)

        downloadExecutor.execute {
            val summary = BatchInstallQueue.runSequential(
                mode = mode,
                items = items,
                isCancelled = { batchCancelled.get() },
                processOne = { idx, total, state ->
                    val app = state.app
                    val rel = state.release ?: return@runSequential BatchItemOutcome(
                        packageName = app.packageName,
                        succeeded = false,
                        skippedOrCancelled = true,
                    )

                    runOnUiThread {
                        activeBatchProgress = BatchProgress(mode, idx, total, app, 0)
                        entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = 0) }
                        renderBatchArea()
                        renderList()
                    }

                    val dl = ApkDownloaderAndInstaller.downloadAndVerify(
                        context = this,
                        app = app,
                        release = rel,
                        strictShaRequired = strictSha,
                        onProgress = { pct ->
                            runOnUiThread {
                                activeBatchProgress = BatchProgress(mode, idx, total, app, pct)
                                entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = pct) }
                                renderBatchArea()
                            }
                        },
                    )

                    if (!dl.success || dl.apkFile == null) {
                        ApkDownloaderAndInstaller.cleanupApkForApp(this, app.id)
                        runOnUiThread {
                            entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = null) }
                            renderList()
                        }
                        return@runSequential BatchItemOutcome(
                            packageName = app.packageName,
                            succeeded = false,
                            errorMessage = verifyErrorText(dl.error),
                        )
                    }

                    if (batchCancelled.get()) {
                        ApkDownloaderAndInstaller.cleanupApkFile(dl.apkFile)
                        runOnUiThread {
                            entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = null) }
                            renderList()
                        }
                        return@runSequential BatchItemOutcome(
                            packageName = app.packageName,
                            succeeded = false,
                            skippedOrCancelled = true,
                        )
                    }

                    runOnUiThread {
                        activeBatchProgress = BatchProgress(mode, idx, total, app, -2)
                        entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = null) }
                        renderBatchArea()
                        renderList()
                    }

                    val installRes = ApkDownloaderAndInstaller.installViaPackageInstallerBlocking(
                        activity = this,
                        app = app,
                        apkFile = dl.apkFile,
                        isUpdate = mode == BatchMode.UPDATE,
                    )
                    ApkDownloaderAndInstaller.cleanupApkFile(dl.apkFile)

                    runOnUiThread {
                        refreshInstalledOnly()
                    }

                    when (installRes) {
                        is ApkDownloaderAndInstaller.SessionInstallResult.Success ->
                            BatchItemOutcome(app.packageName, succeeded = true)
                        is ApkDownloaderAndInstaller.SessionInstallResult.Cancelled ->
                            BatchItemOutcome(app.packageName, succeeded = false, skippedOrCancelled = true, errorMessage = installRes.message)
                        is ApkDownloaderAndInstaller.SessionInstallResult.Failed ->
                            BatchItemOutcome(app.packageName, succeeded = false, errorMessage = installRes.message)
                    }
                },
            )

            batchRunning.set(false)
            runOnUiThread {
                activeBatchProgress = null
                lastBatchSummary = summary
                refreshInstalledOnly()
            }
        }
    }

    private fun verifyErrorText(error: ApkDownloaderAndInstaller.VerifyError?): String = when (error) {
        is ApkDownloaderAndInstaller.VerifyError.ShaMismatch -> getString(R.string.err_sha_mismatch)
        is ApkDownloaderAndInstaller.VerifyError.ShaRequired -> getString(R.string.err_sha_required)
        is ApkDownloaderAndInstaller.VerifyError.SignatureMismatch -> getString(R.string.err_sig_mismatch)
        is ApkDownloaderAndInstaller.VerifyError.PackageMismatch -> getString(R.string.err_pkg_mismatch)
        is ApkDownloaderAndInstaller.VerifyError.DownloadFailed -> getString(R.string.err_download_failed, error.reason)
        null -> getString(R.string.err_download_failed, "Unknown error")
    }
}
