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

    private enum class FilterTab { ALL, UPDATES, INSTALLED, AVAILABLE }

    private val networkExecutor = Executors.newFixedThreadPool(4)
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    private val refreshing = AtomicBoolean(false)

    private var catalog: Catalog? = null
    private val entries = LinkedHashMap<String, AppEntryState>()
    private var activeTab = FilterTab.ALL
    private var activeCategory = "all"
    private var searchQuery = ""
    private var pendingInstallApp: CatalogApp? = null

    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView
    private lateinit var heroMeta: TextView
    private lateinit var heroProgress: ProgressBar
    private lateinit var heroActionBtn: TextView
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
        val pending = pendingInstallApp
        if (pending != null && ApkDownloaderAndInstaller.canRequestInstalls(this)) {
            pendingInstallApp = null
            ApkDownloaderAndInstaller.launchInstaller(this, pending)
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
        renderTabs()
        renderCategories()
        renderList()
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

        val tabs = listOf(
            FilterTab.ALL to "${getString(R.string.filter_all)} (${NumeralFormatter.formatInt(this, visible.size)})",
            FilterTab.UPDATES to "${getString(R.string.filter_updates)} (${NumeralFormatter.formatInt(this, updatesCount)})",
            FilterTab.INSTALLED to "${getString(R.string.filter_installed)} (${NumeralFormatter.formatInt(this, installedCount)})",
            FilterTab.AVAILABLE to "${getString(R.string.filter_available)} (${NumeralFormatter.formatInt(this, availableCount)})",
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
        val q = searchQuery.lowercase()

        val filtered = visibleEntries().filter { s ->
            val tabOk = when (activeTab) {
                FilterTab.ALL -> true
                FilterTab.UPDATES -> s.hasUpdate
                FilterTab.INSTALLED -> s.installed.isInstalled
                FilterTab.AVAILABLE -> !s.installed.isInstalled
            }
            val catOk = activeCategory == "all" || s.app.category.equals(activeCategory, ignoreCase = true)
            val searchOk = q.isEmpty() ||
                s.app.nameEn.lowercase().contains(q) ||
                s.app.nameAr.lowercase().contains(q) ||
                s.app.summaryEn.lowercase().contains(q) ||
                s.app.summaryAr.lowercase().contains(q) ||
                s.app.packageName.lowercase().contains(q)
            tabOk && catOk && searchOk
        }.sortedWith(
            compareByDescending<AppEntryState> { it.hasUpdate }
                .thenByDescending { it.installed.isInstalled }
                .thenByDescending { it.release != null }
                .thenBy { it.app.displayName(arabic).lowercase() }
        )

        if (filtered.isEmpty()) {
            val msg = when {
                searchQuery.isNotEmpty() -> getString(R.string.empty_search)
                activeTab == FilterTab.UPDATES -> getString(R.string.empty_updates)
                activeTab == FilterTab.INSTALLED -> getString(R.string.empty_installed)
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
                    startDownloadAndInstall(state.app, rel)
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
                    startDownloadAndInstall(state.app, rel)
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

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(SahlUi.label(this, app.displayName(arabic), p, 19f, bold = true))
        body.addView(SahlUi.label(this, app.displaySummary(arabic), p, 13.5f, color = p.muted).apply {
            setPadding(0, dp(4), 0, dp(12))
        })

        fun detailRow(label: String, value: String, mono: Boolean = false, copyable: Boolean = false) {
            body.addView(SahlUi.label(this, label, p, 11.5f, bold = true, color = p.muted).apply {
                setPadding(0, dp(6), 0, dp(2))
            })
            body.addView(SahlUi.label(this, value, p, if (mono) 11.5f else 13.5f, color = p.ink).apply {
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

        detailRow(getString(R.string.details_package), app.packageName, mono = true, copyable = true)
        detailRow(getString(R.string.details_repo), app.repo, mono = true)

        if (rel != null) {
            val sizePart = SahlUi.formatSize(this, rel.apkSizeBytes).let { if (it.isNotEmpty()) " ($it)" else "" }
            detailRow(getString(R.string.details_asset), "${rel.apkName}$sizePart", mono = true)
            if (rel.publishedAt.isNotBlank()) {
                detailRow(getString(R.string.details_published), SahlUi.formatIsoDate(this, rel.publishedAt))
            }
            detailRow(
                getString(R.string.details_sha256),
                rel.expectedSha256 ?: getString(R.string.details_sha256_none),
                mono = rel.expectedSha256 != null,
                copyable = rel.expectedSha256 != null,
            )
            detailRow(
                getString(R.string.details_signing),
                CatalogRepository.PINNED_SIGNING_CERT_SHA256,
                mono = true,
                copyable = true,
            )
            detailRow(
                getString(R.string.details_notes),
                rel.releaseNotes.ifBlank { getString(R.string.details_no_notes) }.take(1200),
            )
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(16), 0, 0)
        }

        lateinit var dialog: android.app.Dialog

        if (rel != null) {
            btnRow.addView(SahlUi.pillButton(this, getString(R.string.view_release), primary = false, p = p, compact = true) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.pageUrl))) }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) }
            })

            val primaryLabel = when {
                state.hasUpdate -> getString(R.string.update)
                state.installed.isInstalled -> getString(R.string.reinstall)
                else -> getString(R.string.install)
            }
            btnRow.addView(SahlUi.pillButton(this, primaryLabel, primary = true, p = p, compact = true) {
                dialog.dismiss()
                startDownloadAndInstall(app, rel)
            })
        } else {
            btnRow.addView(SahlUi.pillButton(this, getString(R.string.close), primary = false, p = p, compact = true) {
                dialog.dismiss()
            })
        }

        body.addView(btnRow)
        dialog = SahlUi.styledDialog(this, p, body)
        dialog.show()
    }

    private fun startDownloadAndInstall(app: CatalogApp, release: ReleaseInfo) {
        val current = entries[app.packageName] ?: return
        if (current.downloadProgress != null) return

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

            runOnUiThread {
                val cur = entries[app.packageName]
                if (cur != null) {
                    entries[app.packageName] = cur.copy(downloadProgress = null)
                }
                renderList()

                if (result.success) {
                    val msg = if (result.shaVerified) {
                        getString(R.string.verified_sha_and_sig)
                    } else {
                        getString(R.string.verified_sig_only)
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

                    if (!ApkDownloaderAndInstaller.canRequestInstalls(this)) {
                        pendingInstallApp = app
                        Toast.makeText(this, getString(R.string.err_permission_needed), Toast.LENGTH_LONG).show()
                        ApkDownloaderAndInstaller.openInstallPermissionSettings(this)
                    } else {
                        ApkDownloaderAndInstaller.launchInstaller(this, app)
                    }
                } else {
                    val errText = when (val e = result.error) {
                        is ApkDownloaderAndInstaller.VerifyError.ShaMismatch -> getString(R.string.err_sha_mismatch)
                        is ApkDownloaderAndInstaller.VerifyError.ShaRequired -> getString(R.string.err_sha_required)
                        is ApkDownloaderAndInstaller.VerifyError.SignatureMismatch -> getString(R.string.err_sig_mismatch)
                        is ApkDownloaderAndInstaller.VerifyError.PackageMismatch -> getString(R.string.err_pkg_mismatch)
                        is ApkDownloaderAndInstaller.VerifyError.DownloadFailed -> getString(R.string.err_download_failed, e.reason)
                        null -> getString(R.string.err_download_failed, "Unknown error")
                    }
                    Toast.makeText(this, errText, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
