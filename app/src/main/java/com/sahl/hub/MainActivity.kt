package com.sahl.hub

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.LinearInterpolator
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
    private val queueExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshing = AtomicBoolean(false)
    private val queueWorkerRunning = AtomicBoolean(false)

    private val queueController = InstallQueueController()
    private val iconCache = HashMap<String, Drawable>()
    private val cardHolders = HashMap<String, MutableList<CardProgressHolder>>()

    private var catalog: Catalog? = null
    private val entries = LinkedHashMap<String, AppEntryState>()
    private var activeTab = MainTab.STORE
    private var activeCategory = "all"
    private var activeSort = SortMode.SMART
    private var searchQuery = ""
    private var pendingInstallRequest: PendingInstallAction? = null
    private var showQueueSummary = false
    private var pendingRenderScheduled = false

    private var refreshSpinAnimator: ObjectAnimator? = null
    private var packageReceiverRegistered = false

    private sealed class PendingInstallAction {
        data class Enqueue(val items: List<InstallQueueController.QueueItem>, val mode: BatchMode) : PendingInstallAction()
    }

    private data class CardProgressHolder(
        val progressWrap: LinearLayout,
        val progressLabel: TextView,
        val progressMeta: TextView,
        val progressBar: ProgressBar,
    )

    private lateinit var shieldBtn: ImageView
    private lateinit var refreshBtn: ImageView
    private lateinit var bodyScroll: ScrollView
    private lateinit var bodyContent: LinearLayout
    private lateinit var queueDockContainer: LinearLayout
    private lateinit var bottomNavBar: LinearLayout
    private var searchInputRef: EditText? = null

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pkg = intent.data?.schemeSpecificPart ?: return
            if (entries.containsKey(pkg) || pkg.startsWith("com.sahl.") || pkg.startsWith("com.aly.")) {
                iconCache.remove(pkg)
                refreshInstalledOnly()
            }
        }
    }

    private val coalescedRenderRunnable = Runnable {
        pendingRenderScheduled = false
        if (isFinishing || isDestroyed) return@Runnable
        if (activeTab == MainTab.STORE && searchInputRef?.hasFocus() == true) {
            renderStoreListOnly()
        } else {
            renderCurrentTab()
        }
        renderBottomNav()
        updateShieldBadge()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyIntentTab(intent)
        buildShellUi()
        registerPackageReceiver()
        loadInitialState()
        requestNotificationPermissionIfNeeded()
        refreshAll(syncRemoteCatalog = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (applyIntentTab(intent)) {
            renderCurrentTab()
            renderBottomNav()
        }
    }

    private fun applyIntentTab(intent: Intent?): Boolean {
        val target = intent?.getStringExtra(UpdateNotifier.EXTRA_OPEN_TAB) ?: return false
        if (target == UpdateNotifier.TAB_UPDATES) {
            activeTab = MainTab.UPDATES
            return true
        }
        return false
    }

    override fun onResume() {
        super.onResume()
        if (isRecreatingForConfigChange) return
        refreshInstalledOnly()
        val pending = pendingInstallRequest
        if (pending != null && ApkDownloaderAndInstaller.canRequestInstalls(this)) {
            pendingInstallRequest = null
            when (pending) {
                is PendingInstallAction.Enqueue -> enqueueAndProcess(pending.items, pending.mode)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        refreshSpinAnimator?.cancel()
        mainHandler.removeCallbacks(coalescedRenderRunnable)
        if (packageReceiverRegistered) {
            runCatching { unregisterReceiver(packageChangeReceiver) }
            packageReceiverRegistered = false
        }
        networkExecutor.shutdownNow()
        queueExecutor.shutdownNow()
    }

    private fun registerPackageReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(packageChangeReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(packageChangeReceiver, filter)
            }
            packageReceiverRegistered = true
        }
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

    // =========================================================================
    // Shell Layout (Top Bar + Scrollable Tab Content + Live Queue Dock + Bottom Nav)
    // =========================================================================

    private fun buildShellUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        // Top App Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(8))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(11) }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        titleCol.addView(SahlUi.label(this, getString(R.string.app_name), p, 20f, bold = true))
        titleCol.addView(SahlUi.label(this, getString(R.string.subtitle), p, 12f, color = p.muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })

        shieldBtn = SahlUi.iconButton(this, R.drawable.ic_verified, getString(R.string.audit_title), p, p.green) {
            showSecurityAuditSheet()
        }
        refreshBtn = SahlUi.iconButton(this, R.drawable.ic_refresh, getString(R.string.refresh), p, p.green) {
            refreshAll(syncRemoteCatalog = true)
        }
        val settingsBtn = SahlUi.iconButton(this, R.drawable.ic_settings, getString(R.string.settings), p, p.ink) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        topBar.addView(logo)
        topBar.addView(titleCol)
        topBar.addView(shieldBtn)
        topBar.addView(refreshBtn)
        topBar.addView(settingsBtn)
        root.addView(topBar)

        // Main Scrollable Tab Body
        bodyScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        bodyContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(20))
        }
        bodyScroll.addView(bodyContent)
        root.addView(bodyScroll)

        // Docked Live Download / Install Queue Bar (visible across all tabs)
        queueDockContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            setPadding(dp(12), dp(0), dp(12), dp(6))
        }
        root.addView(queueDockContainer)

        // Bottom Navigation Bar
        val navDivider = View(this).apply {
            setBackgroundColor(p.ring)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
        }
        root.addView(navDivider)

        bottomNavBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(p.surface)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        root.addView(bottomNavBar)

        setRoot(root)
    }

    private fun setRefreshSpinning(active: Boolean) {
        if (active) {
            if (refreshSpinAnimator?.isRunning == true) return
            refreshSpinAnimator = ObjectAnimator.ofFloat(refreshBtn, View.ROTATION, 0f, 360f).apply {
                duration = 900L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
        } else {
            refreshSpinAnimator?.cancel()
            refreshSpinAnimator = null
            refreshBtn.rotation = 0f
        }
    }

    private fun updateShieldBadge() {
        val hasMismatch = visibleEntries().any { it.hasSignatureMismatch }
        shieldBtn.imageTintList = ColorStateList.valueOf(if (hasMismatch) p.orange else p.green)
    }

    // =========================================================================
    // Data Loading & Background Sync
    // =========================================================================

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
        if (visibleEntries().none { it.hasUpdate }) {
            UpdateNotifier.clearNotification(this)
        }
        renderAll()
    }

    private fun refreshAll(syncRemoteCatalog: Boolean) {
        if (!refreshing.compareAndSet(false, true)) return
        setRefreshSpinning(true)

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
                if (isFinishing || isDestroyed) return@runOnUiThread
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
                scheduleCoalescedRender()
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
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val cur = entries[app.packageName] ?: return@runOnUiThread
                            entries[app.packageName] = cur.copy(
                                release = outcome.release,
                                status = outcome.status,
                                errorMessage = outcome.error,
                            )
                            scheduleCoalescedRender()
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
                if (isFinishing || isDestroyed) return@runOnUiThread
                setRefreshSpinning(false)
                if (visibleEntries().none { it.hasUpdate }) {
                    UpdateNotifier.clearNotification(this)
                }
                if (activeTab == MainTab.STORE && searchInputRef?.hasFocus() == true) {
                    renderStoreListOnly()
                    renderBottomNav()
                    renderQueueDock()
                    updateShieldBadge()
                } else {
                    renderAll()
                }
            }
        }
    }

    private fun refreshSingleApp(app: CatalogApp) {
        val cur = entries[app.packageName] ?: return
        entries[app.packageName] = cur.copy(status = CheckStatus.CHECKING, errorMessage = null)
        renderCurrentTab()
        networkExecutor.execute {
            val cachedMap = GitHubReleaseClient.loadCachedReleases(this).toMutableMap()
            val outcome = GitHubReleaseClient.fetchLatestRelease(this, app, cachedMap[app.repo])
            if (outcome.release != null) {
                cachedMap[app.repo] = outcome.release
                GitHubReleaseClient.saveCachedReleases(this, cachedMap)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val latest = entries[app.packageName] ?: return@runOnUiThread
                entries[app.packageName] = latest.copy(
                    release = outcome.release,
                    status = outcome.status,
                    errorMessage = outcome.error,
                )
                renderAll()
            }
        }
    }

    private fun scheduleCoalescedRender() {
        if (pendingRenderScheduled) return
        pendingRenderScheduled = true
        mainHandler.postDelayed(coalescedRenderRunnable, 160L)
    }

    private fun visibleEntries(): List<AppEntryState> =
        entries.values.filter { it.isVisibleInList }

    // =========================================================================
    // Rendering Coordinator
    // =========================================================================

    private fun renderAll() {
        renderBottomNav()
        renderQueueDock()
        renderCurrentTab()
        updateShieldBadge()
    }

    private fun renderBottomNav() {
        bottomNavBar.removeAllViews()
        val updateCount = visibleEntries().count { it.hasUpdate }

        val items = listOf(
            Triple(MainTab.STORE, R.drawable.ic_store, getString(R.string.nav_store)),
            Triple(MainTab.UPDATES, R.drawable.ic_updates, getString(R.string.nav_updates)),
            Triple(MainTab.MY_APPS, R.drawable.ic_apps, getString(R.string.nav_my_apps)),
        )

        for ((tab, iconRes, title) in items) {
            val selected = activeTab == tab
            val tabView = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = SahlUi.ripple(
                    if (selected) SahlUi.shape(p.greenSoft, dp(16)) else null,
                    p.green,
                    dp(16),
                )
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                isClickable = true
                isFocusable = true
                isSelected = selected
                contentDescription = if (tab == MainTab.UPDATES && updateCount > 0) {
                    "$title (${NumeralFormatter.formatInt(context, updateCount)})"
                } else {
                    title
                }
                setOnClickListener {
                    if (activeTab != tab) {
                        activeTab = tab
                        bodyScroll.scrollTo(0, 0)
                        renderBottomNav()
                        renderCurrentTab()
                    }
                }
            }

            val iconWrap = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(if (selected) p.green else p.muted)
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
            }
            iconWrap.addView(icon)

            if (tab == MainTab.UPDATES && updateCount > 0) {
                val badge = TextView(this).apply {
                    text = NumeralFormatter.formatInt(context, updateCount)
                    textSize = 10f
                    typeface = SahlUi.thmanyah(context, bold = true) ?: Typeface.DEFAULT_BOLD
                    setTextColor(if (p.dark) SahlUi.EMERALD_DEEP else Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(dp(5), dp(1), dp(5), dp(1))
                    background = SahlUi.shape(if (p.dark) p.gold else p.green, dp(10))
                    layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END)
                }
                iconWrap.addView(badge)
            }

            tabView.addView(iconWrap)
            tabView.addView(SahlUi.label(
                this,
                title,
                p,
                11.5f,
                bold = selected,
                color = if (selected) p.green else p.muted,
            ).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(0, dp(2), 0, 0)
            })
            bottomNavBar.addView(tabView)
        }
    }

    private fun renderCurrentTab() {
        val preserveSearchFocus = searchInputRef?.hasFocus() == true
        val prevCursor = searchInputRef?.selectionStart ?: 0

        cardHolders.clear()
        bodyContent.removeAllViews()
        searchInputRef = null

        if (!ApkDownloaderAndInstaller.isNetworkConnected(this)) {
            bodyContent.addView(buildOfflineBanner())
        }

        when (activeTab) {
            MainTab.STORE -> renderStoreTab(preserveSearchFocus, prevCursor)
            MainTab.UPDATES -> renderUpdatesTab()
            MainTab.MY_APPS -> renderMyAppsTab()
        }
    }

    private fun buildOfflineBanner(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = SahlUi.shape(p.goldSoft, dp(14), dp(1), p.gold)
        setPadding(dp(12), dp(9), dp(12), dp(9))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
        addView(SahlUi.label(context, getString(R.string.offline_banner), p, 12.5f, bold = true, color = p.goldInk))
    }

    // =========================================================================
    // TAB 1: STORE (Search + Sort + Categories + Quick Setup Packs + Full Catalog)
    // =========================================================================

    private fun renderStoreTab(preserveSearchFocus: Boolean, prevCursor: Int) {
        val arabic = SahlUi.isArabic(this)
        val visible = visibleEntries()

        // Search + Sort Row
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }

        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.shape(p.surface, dp(16), dp(1), p.ring)
            setPadding(dp(12), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) }
        }
        searchBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = ColorStateList.valueOf(p.muted)
            layoutParams = LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(8) }
        })
        lateinit var clearBtn: ImageView
        val searchInput = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setHintTextColor(p.muted)
            setTextColor(p.ink)
            textSize = 14f
            typeface = SahlUi.thmanyah(context, bold = false)
            background = null
            isSingleLine = true
            setText(searchQuery)
            if (preserveSearchFocus) {
                setSelection(prevCursor.coerceIn(0, text.length))
                requestFocus()
            }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val next = s?.toString()?.trim().orEmpty()
                    if (next != searchQuery) {
                        searchQuery = next
                        clearBtn.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                        renderStoreListOnly()
                    }
                }
            })
        }
        searchInputRef = searchInput
        clearBtn = SahlUi.iconButton(this, R.drawable.ic_close, getString(R.string.close), p, p.muted) {
            searchInput.setText("")
        }.apply {
            visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        }
        searchBox.addView(searchInput)
        searchBox.addView(clearBtn)
        searchRow.addView(searchBox)

        // Sort pill button
        val sortBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SahlUi.ripple(
                SahlUi.shape(if (activeSort == SortMode.SMART) p.surface else p.greenSoft, dp(16), dp(1), if (activeSort == SortMode.SMART) p.ring else p.green),
                p.green,
                dp(16),
            )
            setPadding(dp(12), dp(0), dp(12), dp(0))
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, dp(46))
            isClickable = true
            isFocusable = true
            setOnClickListener { showSortDialog() }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_sort)
                imageTintList = ColorStateList.valueOf(if (activeSort == SortMode.SMART) p.ink else p.green)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(4) }
            })
            addView(SahlUi.label(
                context,
                sortLabel(activeSort),
                p,
                12f,
                bold = true,
                color = if (activeSort == SortMode.SMART) p.ink else p.green,
            ))
        }
        searchRow.addView(sortBtn)
        bodyContent.addView(searchRow)

        // Category Chips Row
        val catScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cats = listOf(
            "all" to getString(R.string.cat_all),
            "islamic" to getString(R.string.cat_islamic),
            "communication" to getString(R.string.cat_communication),
            "productivity" to getString(R.string.cat_productivity),
            "media" to getString(R.string.cat_media),
            "system" to getString(R.string.cat_system),
            "tv" to getString(R.string.cat_tv),
        )
        for ((key, label) in cats) {
            val selected = activeCategory == key
            catRow.addView(SahlUi.chip(this, label, p, selected = selected) {
                activeCategory = key
                renderCurrentTab()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(7) }
            })
        }
        catScroll.addView(catRow)
        bodyContent.addView(catScroll)

        // Dynamic Store List Container (holds packs + cards so search updates smoothly without losing keyboard focus)
        val storeDynamic = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "store_dynamic_list"
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        bodyContent.addView(storeDynamic)
        populateStoreDynamicList(storeDynamic, visible, arabic)
    }

    private fun renderStoreListOnly() {
        val dynamic = bodyContent.findViewWithTag<LinearLayout>("store_dynamic_list") ?: return
        cardHolders.clear()
        populateStoreDynamicList(dynamic, visibleEntries(), SahlUi.isArabic(this))
    }

    private fun populateStoreDynamicList(container: LinearLayout, visible: List<AppEntryState>, arabic: Boolean) {
        container.removeAllViews()
        val isTv = ApkDownloaderAndInstaller.isTvDevice(this)

        // Quick Setup Starter Packs (only on unfiltered Store view when uninstalled apps exist)
        if (searchQuery.isEmpty() && activeCategory == "all") {
            val installable = BatchInstallQueue.eligibleForInstallAll(visible, isTvDevice = isTv, arabic = arabic)
            val activePacks = BatchInstallQueue.STARTER_PACKS.mapNotNull { pack ->
                val remaining = BatchInstallQueue.eligibleAppsForPack(pack, visible, isTvDevice = isTv)
                if (remaining.isNotEmpty()) pack to remaining else null
            }

            if (activePacks.isNotEmpty()) {
                val packsHeaderRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
                }
                packsHeaderRow.addView(SahlUi.label(this, getString(R.string.packs_header), p, 14f, bold = true, color = p.ink).apply {
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                })
                if (installable.size >= 2) {
                    packsHeaderRow.addView(SahlUi.label(
                        this,
                        NumeralFormatter.format(this, getString(R.string.install_all_count, installable.size)),
                        p,
                        12.5f,
                        bold = true,
                        color = p.green,
                    ).apply {
                        setPadding(dp(8), dp(4), dp(4), dp(4))
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            showInstallAppsSheet(
                                title = getString(R.string.install_all_title),
                                subtitle = getString(R.string.install_all_sub),
                                eligible = installable,
                            )
                        }
                    })
                }
                container.addView(packsHeaderRow)

                val packsScroll = HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) }
                }
                val packsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for ((pack, remaining) in activePacks) {
                    val accent = SahlUi.parseColor(pack.accentHex, p.green)
                    val packCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = SahlUi.ripple(
                            SahlUi.shape(p.surface, dp(16), dp(1), p.ring),
                            accent,
                            dp(16),
                        )
                        setPadding(dp(13), dp(11), dp(13), dp(11))
                        layoutParams = LinearLayout.LayoutParams(dp(196), WRAP_CONTENT).apply { marginEnd = dp(10) }
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            showInstallAppsSheet(
                                title = pack.displayTitle(arabic),
                                subtitle = pack.displayDesc(arabic),
                                eligible = remaining,
                            )
                        }
                    }
                    val top = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    top.addView(SahlUi.label(this, pack.displayTitle(arabic), p, 14f, bold = true).apply {
                        layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    top.addView(SahlUi.badge(
                        this,
                        NumeralFormatter.formatInt(this, remaining.size),
                        p.greenSoft,
                        p.green,
                    ))
                    packCard.addView(top)
                    packCard.addView(SahlUi.label(this, pack.displayDesc(arabic), p, 11.5f, color = p.muted).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(4), 0, dp(6))
                    })
                    packCard.addView(SahlUi.label(
                        this,
                        NumeralFormatter.format(this, getString(R.string.pack_remaining, remaining.size)),
                        p,
                        11.5f,
                        bold = true,
                        color = p.green,
                    ))
                    packsRow.addView(packCard)
                }
                packsScroll.addView(packsRow)
                container.addView(packsScroll)
            }
        }

        val filtered = visible.filter { state ->
            BatchInstallQueue.matchesSearchAndFilter(
                state = state,
                filter = StoreFilter.ALL,
                query = searchQuery,
                category = activeCategory,
            )
        }
        val sorted = BatchInstallQueue.sortEntries(filtered, activeSort, arabic)

        if (sorted.isEmpty()) {
            val msg = if (activeCategory == "tv") getString(R.string.empty_tv) else getString(R.string.empty_search)
            container.addView(buildEmptyCard(msg))
            return
        }

        for (item in sorted) {
            container.addView(buildAppCard(item, arabic, showChangelogPreview = false))
        }
    }

    // =========================================================================
    // TAB 2: UPDATES (Emerald Hero + Update All + Inline What's New + Recently Released)
    // =========================================================================

    private fun renderUpdatesTab() {
        val arabic = SahlUi.isArabic(this)
        val visible = visibleEntries()
        val installedCount = visible.count { it.installed.isInstalled }
        val updatable = BatchInstallQueue.orderForUpdateBatch(visible, packageName, arabic)

        // Emerald Hero Card
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.shape(
                if (p.dark) SahlUi.EMERALD_CARD else SahlUi.EMERALD,
                dp(20),
                dp(1),
                if (p.dark) p.ring else Color.TRANSPARENT,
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
        val titleText = when {
            refreshing.get() -> getString(R.string.summary_checking)
            updatable.isNotEmpty() -> NumeralFormatter.format(this, getString(R.string.summary_updates_ready, updatable.size))
            else -> NumeralFormatter.format(this, getString(R.string.summary_all_up_to_date, installedCount))
        }
        heroTextCol.addView(SahlUi.label(this, titleText, p, 17.5f, bold = true, color = Color.WHITE))
        heroTextCol.addView(SahlUi.label(
            this,
            NumeralFormatter.format(this, getString(R.string.summary_installed_count, installedCount, visible.size)),
            p,
            12.5f,
            color = 0xFFD9ECE5.toInt(),
        ).apply { setPadding(0, dp(3), 0, 0) })
        heroHeader.addView(heroTextCol)

        if (updatable.isNotEmpty()) {
            heroHeader.addView(SahlUi.pillButton(
                this,
                NumeralFormatter.format(this, getString(R.string.update_all_count, updatable.size)),
                primary = true,
                p = p,
                fillOverride = if (p.dark) p.green else SahlUi.GOLD_LIGHT_MODE,
                compact = true,
            ) {
                val items = updatable.mapNotNull { s ->
                    s.release?.let { InstallQueueController.QueueItem(s.app, it, isUpdate = true) }
                }
                requestQueueOrPermission(items, BatchMode.UPDATE)
            }.apply {
                if (!p.dark) setTextColor(SahlUi.EMERALD_DEEP)
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) }
            })
        } else {
            heroHeader.addView(SahlUi.pillButton(
                this,
                getString(R.string.check_now),
                primary = true,
                p = p,
                fillOverride = if (p.dark) p.green else 0x33FFFFFF,
                compact = true,
            ) {
                refreshAll(syncRemoteCatalog = true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) }
            })
        }
        heroCard.addView(heroHeader)

        // Suite Coverage / Refresh Progress Bar
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = visible.size.coerceAtLeast(1)
            isIndeterminate = refreshing.get()
            if (!refreshing.get()) progress = installedCount
            progressTintList = ColorStateList.valueOf(SahlUi.GOLD)
            indeterminateTintList = ColorStateList.valueOf(SahlUi.GOLD)
            progressBackgroundTintList = ColorStateList.valueOf(0x33FFFFFF)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(6)).apply { topMargin = dp(12) }
        }
        heroCard.addView(bar)

        val lastChecked = SahlUi.formatTimestamp(this, SahlUi.lastCheckMs(this))
        val sourceText = if (catalog?.fromRemote == true) {
            getString(R.string.catalog_source_remote)
        } else {
            getString(R.string.catalog_source_bundled)
        }
        heroCard.addView(SahlUi.label(
            this,
            "${getString(R.string.last_checked, lastChecked)} · $sourceText",
            p,
            11.5f,
            color = 0xFFB8DCD0.toInt(),
        ).apply { setPadding(0, dp(8), 0, 0) })
        bodyContent.addView(heroCard)

        // Available Updates Section
        if (updatable.isNotEmpty()) {
            for (item in updatable) {
                bodyContent.addView(buildAppCard(item, arabic, showChangelogPreview = true))
            }
        } else {
            bodyContent.addView(buildEmptyCard(getString(R.string.empty_updates)).apply {
                (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(16)
            })
        }

        // Recently Released Feed across the Sahl Suite
        val recentlyReleased = BatchInstallQueue.sortEntries(
            visible.filter { it.release != null && it.release.publishedAt.isNotBlank() },
            SortMode.RECENT,
            arabic,
        ).take(8)
        if (recentlyReleased.isNotEmpty()) {
            bodyContent.addView(SahlUi.label(this, getString(R.string.recently_released_header), p, 14.5f, bold = true, color = p.green).apply {
                setPadding(dp(2), dp(8), dp(2), dp(8))
            })
            for (item in recentlyReleased) {
                bodyContent.addView(buildAppCard(item, arabic, showChangelogPreview = true))
            }
        }
    }

    // =========================================================================
    // TAB 3: MY APPS (Suite Security Health Card + Installed Apps + Share/Export)
    // =========================================================================

    private fun renderMyAppsTab() {
        val arabic = SahlUi.isArabic(this)
        val visible = visibleEntries()
        val installed = visible
            .filter { it.installed.isInstalled }
            .sortedWith(
                compareByDescending<AppEntryState> { it.hasUpdate }
                    .thenBy { it.app.displayName(arabic).lowercase() }
            )
        val verifiedCount = installed.count { it.installed.signatureStatus == SignatureStatus.VERIFIED_SAHL }
        val mismatchCount = installed.count { it.hasSignatureMismatch }
        val silentReadyCount = installed.count { it.installed.supportsSilentUpdate(Build.VERSION.SDK_INT, packageName) }
        val isTv = ApkDownloaderAndInstaller.isTvDevice(this)
        val missingCompatible = BatchInstallQueue.eligibleForInstallAll(visible, isTvDevice = isTv, arabic = arabic)

        // Suite Security & Health Card
        val healthCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.shape(
                p.surface,
                dp(20),
                dp(1),
                if (mismatchCount > 0) p.orange else p.green,
            )
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_verified)
            imageTintList = ColorStateList.valueOf(if (mismatchCount > 0) p.orange else p.green)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) }
        })
        val hCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val headline = when {
            installed.isEmpty() -> getString(R.string.audit_none_installed)
            mismatchCount > 0 -> NumeralFormatter.format(
                this,
                getString(R.string.audit_some_mismatch, verifiedCount, installed.size, mismatchCount),
            )
            else -> NumeralFormatter.format(this, getString(R.string.audit_all_verified, verifiedCount))
        }
        hCol.addView(SahlUi.label(this, headline, p, 14.5f, bold = true, color = if (mismatchCount > 0) p.orange else p.green))
        if (installed.isNotEmpty()) {
            hCol.addView(SahlUi.label(
                this,
                NumeralFormatter.format(this, getString(R.string.audit_silent_summary, silentReadyCount, installed.size)),
                p,
                12f,
                color = p.muted,
            ).apply { setPadding(0, dp(2), 0, 0) })
        }
        top.addView(hCol)
        healthCard.addView(top)

        // Quick Actions Row inside Health Card
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        btnRow.addView(SahlUi.pillButton(this, getString(R.string.audit_title), primary = false, p = p, compact = true) {
            showSecurityAuditSheet()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        if (installed.isNotEmpty()) {
            btnRow.addView(SahlUi.pillButton(this, getString(R.string.audit_export_suite), primary = false, p = p, compact = true) {
                shareInstalledSuite()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
        } else if (missingCompatible.isNotEmpty()) {
            btnRow.addView(SahlUi.pillButton(
                this,
                NumeralFormatter.format(this, getString(R.string.install_all_count, missingCompatible.size)),
                primary = true,
                p = p,
                compact = true,
            ) {
                showInstallAppsSheet(
                    title = getString(R.string.install_all_title),
                    subtitle = getString(R.string.install_all_sub),
                    eligible = missingCompatible,
                )
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
        }
        healthCard.addView(btnRow)
        bodyContent.addView(healthCard)

        if (installed.isEmpty()) {
            bodyContent.addView(buildEmptyCard(getString(R.string.empty_installed)))
            return
        }

        for (item in installed) {
            bodyContent.addView(buildAppCard(item, arabic, showChangelogPreview = false))
        }
    }

    // =========================================================================
    // Live Queue Dock (visible above Bottom Nav across every tab)
    // =========================================================================

    private fun renderQueueDock() {
        queueDockContainer.removeAllViews()
        val snap = queueController.snapshot()
        val arabic = SahlUi.isArabic(this)

        if (snap.isRunning && snap.active != null) {
            val activeItem = snap.active
            val prog = snap.activeProgress ?: DownloadProgress(DownloadPhase.DOWNLOADING)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.shape(
                    if (p.dark) SahlUi.EMERALD_CARD else SahlUi.EMERALD,
                    dp(18),
                    dp(1),
                    SahlUi.GOLD,
                )
                setPadding(dp(14), dp(11), dp(12), dp(11))
            }
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            }
            val titleFmt = if (activeItem.isUpdate) R.string.batch_updating_progress else R.string.batch_installing_progress
            val title = NumeralFormatter.format(
                this,
                getString(titleFmt, snap.currentIndexOneBased, snap.totalInSession, activeItem.app.displayName(arabic)),
            )
            textCol.addView(SahlUi.label(this, title, p, 13.5f, bold = true, color = Color.WHITE).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            textCol.addView(SahlUi.label(this, formatProgressSubline(prog), p, 11.5f, color = 0xFFD9ECE5.toInt()).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
            topRow.addView(textCol)

            topRow.addView(SahlUi.pillButton(this, getString(R.string.cancel), primary = false, p = p, compact = true) {
                queueController.cancelAll()
                renderQueueDock()
            }.apply {
                setTextColor(Color.WHITE)
                background = SahlUi.ripple(
                    SahlUi.shape(Color.TRANSPARENT, dp(16), dp(1), 0x66FFFFFF),
                    Color.WHITE,
                    dp(16),
                )
            })
            card.addView(topRow)

            card.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = prog.phase != DownloadPhase.DOWNLOADING
                if (prog.phase == DownloadPhase.DOWNLOADING) progress = prog.percent.coerceIn(0, 100)
                progressTintList = ColorStateList.valueOf(SahlUi.GOLD)
                indeterminateTintList = ColorStateList.valueOf(SahlUi.GOLD)
                progressBackgroundTintList = ColorStateList.valueOf(0x33FFFFFF)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(6)).apply { topMargin = dp(8) }
            })
            queueDockContainer.addView(card)
            return
        }

        if (showQueueSummary && (snap.completedCount > 0 || snap.failedItems.isNotEmpty() || snap.cancelledCount > 0)) {
            val hasIssues = snap.failedItems.isNotEmpty() || snap.cancelledCount > 0
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = SahlUi.shape(p.greenSoft, dp(16), dp(1), if (hasIssues) p.gold else p.green)
                setPadding(dp(12), dp(10), dp(10), dp(10))
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            }
            val headline = if (snap.mode == BatchMode.UPDATE) {
                getString(R.string.batch_summary_updated, snap.completedCount, snap.totalInSession)
            } else {
                getString(R.string.batch_summary_installed, snap.completedCount, snap.totalInSession)
            }
            col.addView(SahlUi.label(this, NumeralFormatter.format(this, headline), p, 13f, bold = true, color = p.green))
            if (hasIssues) {
                val issueCount = snap.failedItems.size + snap.cancelledCount
                col.addView(SahlUi.label(
                    this,
                    NumeralFormatter.format(this, getString(R.string.batch_summary_with_issues, snap.completedCount, issueCount)),
                    p,
                    11.5f,
                    color = p.muted,
                ))
            }
            card.addView(col)

            if (snap.failedItems.isNotEmpty()) {
                val retryItems = snap.failedItems.map { it.first }
                card.addView(SahlUi.pillButton(
                    this,
                    NumeralFormatter.format(this, getString(R.string.retry_failed, retryItems.size)),
                    primary = true,
                    p = p,
                    compact = true,
                ) {
                    showQueueSummary = false
                    requestQueueOrPermission(retryItems, snap.mode)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) }
                })
            }

            card.addView(SahlUi.iconButton(this, R.drawable.ic_close, getString(R.string.dismiss), p, p.muted) {
                showQueueSummary = false
                queueController.clearSessionStats()
                renderQueueDock()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            })
            queueDockContainer.addView(card)
        }
    }

    // =========================================================================
    // App Card Builder + In-Place Zero-Jank Progress Updates
    // =========================================================================

    private fun buildAppCard(
        state: AppEntryState,
        arabic: Boolean,
        showChangelogPreview: Boolean,
    ): View {
        val app = state.app
        val rel = state.release
        val accent = SahlUi.parseColor(app.accent, p.green)

        val borderColor = when {
            state.hasSignatureMismatch -> p.orange
            state.hasUpdate -> p.gold
            else -> p.ring
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.ripple(SahlUi.shape(p.surface, dp(18), dp(1), borderColor), p.green, dp(18))
            setPadding(dp(14), dp(13), dp(14), dp(13))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
            isClickable = true
            isFocusable = true
            setOnClickListener { showAppDetailDialog(state) }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        topRow.addView(buildAppIconView(app, state.installed.isInstalled, accent))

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

        // Optional inline "What's New" preview on Updates & Recently Released cards
        if (showChangelogPreview && rel != null) {
            val preview = BatchInstallQueue.previewReleaseNotes(rel.releaseNotes)
            if (preview.isNotBlank()) {
                card.addView(SahlUi.label(this, preview, p, 12f, color = p.ink).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    background = SahlUi.shape(p.surfaceAlt, dp(10))
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(9) }
                })
            }
        }

        // Metadata Row: version badge + relative age + size + SHA/Key shield + silent/mismatch pill
        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, 0)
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
                getString(R.string.version_latest, VersionComparator.formatTagDisplay(rel.tagName)),
            )
            state.status == CheckStatus.CHECKING -> getString(R.string.status_checking)
            state.status == CheckStatus.ERROR -> getString(R.string.status_error)
            state.status == CheckStatus.NO_RELEASE -> getString(R.string.status_no_release)
            else -> ""
        }

        if (versionText.isNotEmpty()) {
            val (badgeBg, badgeFg) = when {
                state.hasUpdate -> p.goldSoft to p.goldInk
                state.isUpToDate -> p.greenSoft to p.green
                state.status == CheckStatus.ERROR -> p.redSoft to p.red
                else -> p.surfaceAlt to p.muted
            }
            metaRow.addView(SahlUi.badge(this, versionText, badgeBg, badgeFg))
        }

        if (state.hasSignatureMismatch) {
            metaRow.addView(SahlUi.badge(this, getString(R.string.badge_key_mismatch), p.redSoft, p.red).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }
            })
        } else if (rel != null) {
            val age = MarkdownFormatter.formatRelativeAge(this, rel.publishedAt)
            val sizeStr = SahlUi.formatSize(this, rel.apkSizeBytes)
            val detailMeta = listOf(age, sizeStr).filter { it.isNotBlank() }.joinToString(" · ")
            if (detailMeta.isNotEmpty()) {
                metaRow.addView(SahlUi.label(this, detailMeta, p, 11.5f, color = p.muted).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) }
                })
            }

            val hasSha = !rel.expectedSha256.isNullOrBlank()
            metaRow.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_verified)
                imageTintList = ColorStateList.valueOf(if (hasSha) p.green else p.muted)
                contentDescription = getString(if (hasSha) R.string.sha_present_badge else R.string.sha_missing_badge)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginStart = dp(6) }
            })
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

        // Inline Progress Area (kept attached to cardHolders for zero-jank in-place updates!)
        val progWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(9), 0, 0)
            visibility = if (state.downloadProgress != null) View.VISIBLE else View.GONE
        }
        val progHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val progLabel = SahlUi.label(this, "", p, 12f, bold = true, color = p.green).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val progMeta = SahlUi.label(this, "", p, 11f, color = p.muted)
        progHeader.addView(progLabel)
        progHeader.addView(progMeta)
        progWrap.addView(progHeader)

        val progBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(p.green)
            indeterminateTintList = ColorStateList.valueOf(p.gold)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(7)).apply { topMargin = dp(4) }
        }
        progWrap.addView(progBar)
        card.addView(progWrap)

        val holder = CardProgressHolder(progWrap, progLabel, progMeta, progBar)
        cardHolders.getOrPut(app.packageName) { mutableListOf() }.add(holder)
        state.downloadProgress?.let { bindCardProgress(holder, it) }

        return card
    }

    private fun bindCardProgress(holder: CardProgressHolder, prog: DownloadProgress) {
        holder.progressWrap.visibility = View.VISIBLE
        when (prog.phase) {
            DownloadPhase.QUEUED -> {
                holder.progressLabel.text = getString(R.string.status_queued)
                holder.progressMeta.text = ""
                holder.progressBar.isIndeterminate = true
            }
            DownloadPhase.DOWNLOADING -> {
                holder.progressLabel.text = NumeralFormatter.format(this, getString(R.string.downloading, prog.percent.coerceIn(0, 100)))
                val parts = ArrayList<String>(2)
                if (prog.totalBytes > 0L) {
                    parts.add("${SahlUi.formatSize(this, prog.bytesDownloaded)} / ${SahlUi.formatSize(this, prog.totalBytes)}")
                }
                val speed = MarkdownFormatter.formatSpeed(this, prog.speedBytesPerSec)
                if (speed.isNotBlank()) parts.add(speed)
                holder.progressMeta.text = parts.joinToString(" · ")
                holder.progressBar.isIndeterminate = false
                holder.progressBar.progress = prog.percent.coerceIn(0, 100)
            }
            DownloadPhase.VERIFYING -> {
                holder.progressLabel.text = getString(R.string.verifying)
                holder.progressMeta.text = ""
                holder.progressBar.isIndeterminate = true
            }
            DownloadPhase.INSTALLING -> {
                holder.progressLabel.text = getString(R.string.batch_phase_installing)
                holder.progressMeta.text = ""
                holder.progressBar.isIndeterminate = true
            }
        }
    }

    private fun formatProgressSubline(prog: DownloadProgress): String = when (prog.phase) {
        DownloadPhase.QUEUED -> getString(R.string.status_queued)
        DownloadPhase.VERIFYING -> getString(R.string.batch_phase_verifying)
        DownloadPhase.INSTALLING -> getString(R.string.batch_phase_installing)
        DownloadPhase.DOWNLOADING -> {
            val base = NumeralFormatter.format(this, getString(R.string.downloading, prog.percent.coerceIn(0, 100)))
            val speed = MarkdownFormatter.formatSpeed(this, prog.speedBytesPerSec)
            val size = if (prog.totalBytes > 0L) {
                "${SahlUi.formatSize(this, prog.bytesDownloaded)}/${SahlUi.formatSize(this, prog.totalBytes)}"
            } else {
                ""
            }
            listOf(base, size, speed).filter { it.isNotBlank() }.joinToString(" · ")
        }
    }

    private fun buildAppIconView(app: CatalogApp, installed: Boolean, accent: Int): View {
        val size = dp(48)
        val cacheKey = "${app.packageName}:${if (installed) "real" else "glyph"}:${p.dark}"
        val cached = iconCache[cacheKey]
        val drawable = cached ?: run {
            val loaded: Drawable? = if (installed) {
                runCatching { packageManager.getApplicationIcon(app.packageName) }.getOrNull()
            } else {
                null
            }
            (loaded ?: AppGlyphDrawable(app.id, app.category, accent, p.dark)).also {
                iconCache[cacheKey] = it
            }
        }
        return ImageView(this).apply {
            setImageDrawable(drawable)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
    }

    private fun buildCardActionButton(state: AppEntryState): View {
        val prog = state.downloadProgress
        if (prog != null) {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (prog.phase == DownloadPhase.QUEUED) {
                    addView(SahlUi.badge(context, getString(R.string.status_queued), p.greenSoft, p.green))
                }
                if (prog.phase == DownloadPhase.QUEUED || prog.phase == DownloadPhase.DOWNLOADING) {
                    addView(SahlUi.iconButton(context, R.drawable.ic_close, getString(R.string.cancel), p, p.muted) {
                        queueController.cancelPackage(state.app.packageName)
                        entries[state.app.packageName]?.let { entries[state.app.packageName] = it.copy(downloadProgress = null) }
                        renderQueueDock()
                        renderCurrentTab()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                    })
                } else {
                    addView(ProgressBar(context).apply {
                        indeterminateTintList = ColorStateList.valueOf(p.green)
                        layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                    })
                }
            }
        }

        val rel = state.release
        return when {
            state.status == CheckStatus.ERROR && rel == null -> {
                SahlUi.pillButton(this, getString(R.string.retry), primary = false, p = p, compact = true) {
                    refreshSingleApp(state.app)
                }
            }
            state.hasUpdate && rel != null -> {
                SahlUi.pillButton(this, getString(R.string.update), primary = true, p = p, compact = true) {
                    requestQueueOrPermission(
                        listOf(InstallQueueController.QueueItem(state.app, rel, isUpdate = true)),
                        BatchMode.UPDATE,
                    )
                }
            }
            !state.installed.isInstalled && rel != null -> {
                SahlUi.pillButton(this, getString(R.string.install), primary = true, p = p, compact = true) {
                    requestQueueOrPermission(
                        listOf(InstallQueueController.QueueItem(state.app, rel, isUpdate = false)),
                        BatchMode.INSTALL,
                    )
                }
            }
            state.installed.isInstalled && state.installed.canLaunch && state.app.packageName != packageName -> {
                SahlUi.pillButton(this, getString(R.string.open_app), primary = false, p = p, compact = true) {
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

    private fun buildEmptyCard(message: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = SahlUi.shape(p.surface, dp(18), dp(1), p.ring)
        setPadding(dp(24), dp(34), dp(24), dp(34))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        addView(SahlUi.label(context, message, p, 14.5f, color = p.muted).apply {
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
        })
    }

    // =========================================================================
    // Dialogs & Bottom Sheets (Sort, App Details + Version History, Security Audit, Packs)
    // =========================================================================

    private fun sortLabel(mode: SortMode): String = when (mode) {
        SortMode.SMART -> getString(R.string.sort_smart)
        SortMode.RECENT -> getString(R.string.sort_recent)
        SortMode.NAME -> getString(R.string.sort_name)
        SortMode.SIZE -> getString(R.string.sort_size)
    }

    private fun showSortDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(SahlUi.label(this, getString(R.string.sort_label), p, 18f, bold = true).apply {
            setPadding(0, 0, 0, dp(10))
        })
        lateinit var dialog: android.app.Dialog
        for (mode in SortMode.entries) {
            val isSel = activeSort == mode
            box.addView(SahlUi.label(this, sortLabel(mode), p, 15f, bold = isSel, color = if (isSel) p.green else p.ink).apply {
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = SahlUi.ripple(if (isSel) SahlUi.shape(p.greenSoft, dp(12)) else null, p.green, dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    activeSort = mode
                    dialog.dismiss()
                    renderCurrentTab()
                }
            })
        }
        dialog = SahlUi.styledDialog(this, p, box)
        dialog.show()
    }

    private fun showAppDetailDialog(state: AppEntryState) {
        val arabic = SahlUi.isArabic(this)
        val app = state.app
        val rel = state.release
        val accent = SahlUi.parseColor(app.accent, p.green)

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: android.app.Dialog

        // Header: icon + app name + badges
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        header.addView(buildAppIconView(app, state.installed.isInstalled, accent))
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
            "tv" -> getString(R.string.cat_tv)
            else -> app.category
        }
        val badgesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        badgesRow.addView(SahlUi.badge(this, catLabel, p.greenSoft, p.green))
        if (state.installed.supportsSilentUpdate(Build.VERSION.SDK_INT, packageName)) {
            badgesRow.addView(SahlUi.badge(this, getString(R.string.badge_silent_ready), p.goldSoft, p.goldInk).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }
            })
        } else if (BatchInstallQueue.isTvOnlyApp(app)) {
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

        // Signature mismatch warning with 1-tap Uninstall helper
        if (state.hasSignatureMismatch) {
            val warn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.shape(p.redSoft, dp(14), dp(1), p.red)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
                addView(SahlUi.label(context, getString(R.string.sig_mismatch_warning), p, 12.5f, color = p.red))
            }
            if (app.packageName != packageName) {
                warn.addView(SahlUi.pillButton(this, getString(R.string.uninstall), primary = false, p = p, danger = true, compact = true) {
                    dialog.dismiss()
                    ApkDownloaderAndInstaller.uninstallApp(this, app.packageName)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) }
                })
            }
            body.addView(warn)
        }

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
            rel?.let { MarkdownFormatter.formatRelativeAge(this, it.publishedAt).ifBlank { SahlUi.formatIsoDate(this, it.publishedAt) } }.orEmpty().ifBlank { "—" },
        ))
        body.addView(strip)

        // Primary CTA Row (Open + Update/Install)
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
            primaryRow.addView(SahlUi.pillButton(this, primaryLabel, primary = true, p = p) {
                dialog.dismiss()
                requestQueueOrPermission(
                    listOf(InstallQueueController.QueueItem(app, rel, isUpdate = state.installed.isInstalled)),
                    if (state.installed.isInstalled) BatchMode.UPDATE else BatchMode.INSTALL,
                )
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.3f)
            })
        }
        if (primaryRow.childCount > 0) body.addView(primaryRow)

        // Quick Actions Row: Share, App Info, Uninstall, GitHub
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) }
        }
        fun quickAction(iconRes: Int, label: String, tint: Int = p.ink, isLast: Boolean = false, onClick: () -> Unit): View =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = SahlUi.ripple(SahlUi.shape(p.surfaceAlt, dp(12), dp(1), p.ring), p.green, dp(12))
                setPadding(dp(8), dp(9), dp(8), dp(9))
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (!isLast) marginEnd = dp(6)
                }
                addView(ImageView(context).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(tint)
                    layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(4) }
                })
                addView(SahlUi.label(context, label, p, 11f, bold = true, color = tint).apply {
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
            if (app.packageName != packageName) {
                quickRow.addView(quickAction(R.drawable.ic_delete, getString(R.string.uninstall), tint = p.red) {
                    dialog.dismiss()
                    ApkDownloaderAndInstaller.uninstallApp(this, app.packageName)
                })
            }
        }
        quickRow.addView(quickAction(R.drawable.ic_open, getString(R.string.action_github), isLast = true) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(shareUrl))) }
        })
        body.addView(quickRow)

        // Rich Markdown What's New section
        if (rel != null) {
            body.addView(SahlUi.label(this, getString(R.string.whats_new), p, 14f, bold = true, color = p.green).apply {
                setPadding(0, dp(2), 0, dp(6))
            })
            val formattedNotes = MarkdownFormatter.formatReleaseNotes(rel.releaseNotes, p)
                .ifBlank { getString(R.string.details_no_notes) }
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
                addView(SahlUi.label(context, formattedNotes, p, 13f, color = p.ink))
            })
        }

        // Expandable Version History Section (lazy-fetched on demand!)
        val historySection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        val loadHistoryBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.ripple(SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring), p.green, dp(14))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isClickable = true
            isFocusable = true
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_history)
                imageTintList = ColorStateList.valueOf(p.green)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) }
            })
            addView(SahlUi.label(context, getString(R.string.load_history), p, 13f, bold = true, color = p.green))
        }
        loadHistoryBtn.setOnClickListener {
            historySection.removeAllViews()
            historySection.addView(SahlUi.label(this, getString(R.string.version_history), p, 14f, bold = true, color = p.green).apply {
                setPadding(0, dp(2), 0, dp(6))
            })
            val loadingText = SahlUi.label(this, getString(R.string.loading_history), p, 12.5f, color = p.muted).apply {
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            historySection.addView(loadingText)

            networkExecutor.execute {
                val releases = GitHubReleaseClient.fetchReleaseHistory(this, app, limit = 6)
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    historySection.removeView(loadingText)
                    if (releases.isEmpty()) {
                        historySection.addView(SahlUi.label(this, getString(R.string.history_empty), p, 12.5f, color = p.muted))
                        return@runOnUiThread
                    }
                    val listBox = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring)
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                    }
                    releases.forEachIndexed { idx, hRel ->
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(4), dp(8), dp(4), dp(8))
                        }
                        val top = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        val tagCol = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
                        }
                        val tagText = NumeralFormatter.format(this, VersionComparator.formatTagDisplay(hRel.tagName))
                        val metaStr = listOf(
                            SahlUi.formatIsoDate(this, hRel.publishedAt),
                            SahlUi.formatSize(this, hRel.apkSizeBytes),
                        ).filter { it.isNotBlank() }.joinToString(" · ")
                        tagCol.addView(SahlUi.label(this, tagText, p, 13.5f, bold = true, color = p.ink))
                        if (metaStr.isNotBlank()) {
                            tagCol.addView(SahlUi.label(this, metaStr, p, 11f, color = p.muted))
                        }
                        top.addView(tagCol)

                        val isCurrent = state.installed.isInstalled &&
                            VersionComparator.isSameVersion(
                                installedVersionName = state.installed.versionName,
                                installedVersionCode = state.installed.versionCode,
                                remoteTag = hRel.tagName,
                            )
                        if (isCurrent) {
                            top.addView(SahlUi.badge(this, getString(R.string.current_version_badge), p.greenSoft, p.green))
                        } else {
                            top.addView(SahlUi.pillButton(
                                this,
                                NumeralFormatter.format(this, getString(R.string.install_version, VersionComparator.formatTagDisplay(hRel.tagName))),
                                primary = false,
                                p = p,
                                compact = true,
                            ) {
                                dialog.dismiss()
                                requestQueueOrPermission(
                                    listOf(InstallQueueController.QueueItem(app, hRel, isUpdate = state.installed.isInstalled)),
                                    if (state.installed.isInstalled) BatchMode.UPDATE else BatchMode.INSTALL,
                                )
                            })
                        }
                        row.addView(top)
                        val notePreview = BatchInstallQueue.previewReleaseNotes(hRel.releaseNotes, maxChars = 150)
                        if (notePreview.isNotBlank()) {
                            row.addView(SahlUi.label(this, notePreview, p, 11.5f, color = p.muted).apply {
                                setPadding(0, dp(4), 0, 0)
                            })
                        }
                        listBox.addView(row)
                        if (idx < releases.lastIndex) {
                            listBox.addView(View(this).apply {
                                setBackgroundColor(p.ring)
                                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
                            })
                        }
                    }
                    historySection.addView(listBox)
                    SahlUi.applyFont(historySection)
                }
            }
        }
        historySection.addView(loadHistoryBtn)
        body.addView(historySection)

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
            techRow(getString(R.string.details_asset), rel.apkName, mono = true)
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

    private fun showSecurityAuditSheet() {
        val arabic = SahlUi.isArabic(this)
        val installed = visibleEntries()
            .filter { it.installed.isInstalled }
            .sortedBy { it.app.displayName(arabic).lowercase() }
        val verifiedCount = installed.count { it.installed.signatureStatus == SignatureStatus.VERIFIED_SAHL }
        val mismatchCount = installed.count { it.hasSignatureMismatch }
        val silentCount = installed.count { it.installed.supportsSilentUpdate(Build.VERSION.SDK_INT, packageName) }

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: android.app.Dialog

        body.addView(SahlUi.label(this, getString(R.string.audit_title), p, 19f, bold = true))
        body.addView(SahlUi.label(this, getString(R.string.audit_subtitle), p, 12.5f, color = p.muted).apply {
            setPadding(0, dp(3), 0, dp(12))
        })

        // Diagnostics Strip: API Quota + Cache Usage
        val rl = GitHubReleaseClient.lastRateLimit
        val apiText = when {
            rl.usedWebFallback -> getString(R.string.audit_api_fallback)
            rl.limit > 0 -> NumeralFormatter.format(this, getString(R.string.audit_api_quota_val, rl.remaining, rl.limit))
            else -> getString(R.string.audit_api_not_checked)
        }
        val cacheBytes = ApkDownloaderAndInstaller.calculateCacheSizeBytes(this)
        val cacheText = SahlUi.formatSize(this, cacheBytes).ifBlank { NumeralFormatter.format(this, "0 KB") }

        val diagBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            addView(SahlUi.label(context, getString(R.string.audit_api_quota), p, 11f, bold = true, color = p.muted))
            addView(SahlUi.label(context, apiText, p, 13f, bold = true, color = p.ink).apply {
                setPadding(0, dp(2), 0, dp(8))
            })
            addView(SahlUi.label(context, getString(R.string.audit_cache_usage), p, 11f, bold = true, color = p.muted))
            addView(SahlUi.label(context, cacheText, p, 13f, bold = true, color = p.ink).apply {
                setPadding(0, dp(2), 0, dp(8))
            })
            addView(SahlUi.label(context, getString(R.string.details_signing), p, 11f, bold = true, color = p.muted))
            addView(SahlUi.label(context, CatalogRepository.PINNED_SIGNING_CERT_SHA256, p, 10.5f, color = p.green).apply {
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(2), 0, 0)
            })
        }
        body.addView(diagBox)

        // Installed Apps Verification List
        body.addView(SahlUi.label(this, getString(R.string.audit_installed_apps), p, 13.5f, bold = true, color = p.green).apply {
            setPadding(0, dp(2), 0, dp(6))
        })
        val summaryLine = when {
            installed.isEmpty() -> getString(R.string.audit_none_installed)
            mismatchCount > 0 -> NumeralFormatter.format(this, getString(R.string.audit_some_mismatch, verifiedCount, installed.size, mismatchCount))
            else -> NumeralFormatter.format(this, getString(R.string.audit_all_verified, verifiedCount))
        }
        body.addView(SahlUi.label(this, "$summaryLine · ${NumeralFormatter.format(this, getString(R.string.audit_silent_summary, silentCount, installed.size))}", p, 12f, color = p.muted).apply {
            setPadding(0, 0, 0, dp(8))
        })

        if (installed.isNotEmpty()) {
            val listWrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.shape(p.surfaceAlt, dp(14), dp(1), p.ring)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            }
            installed.forEachIndexed { idx, s ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
                }
                col.addView(SahlUi.label(this, s.app.displayName(arabic), p, 13.5f, bold = true))
                val ver = NumeralFormatter.format(this, VersionComparator.formatTagDisplay(s.installed.versionName ?: "?"))
                val sub = if (s.installed.supportsSilentUpdate(Build.VERSION.SDK_INT, packageName)) {
                    "$ver · ${getString(R.string.badge_silent_ready)}"
                } else {
                    ver
                }
                col.addView(SahlUi.label(this, sub, p, 11f, color = p.muted))
                row.addView(col)

                val ok = s.installed.signatureStatus == SignatureStatus.VERIFIED_SAHL
                row.addView(SahlUi.badge(
                    this,
                    getString(if (ok) R.string.audit_verified_short else R.string.audit_mismatch_short),
                    if (ok) p.greenSoft else p.redSoft,
                    if (ok) p.green else p.red,
                ))
                listWrap.addView(row)
                if (idx < installed.lastIndex) {
                    listWrap.addView(View(this).apply {
                        setBackgroundColor(p.ring)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
                    })
                }
            }
            body.addView(listWrap)

            body.addView(SahlUi.pillButton(this, getString(R.string.audit_export_suite), primary = true, p = p) {
                dialog.dismiss()
                shareInstalledSuite()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            })
        }

        dialog = SahlUi.bottomSheetDialog(this, p, body)
        dialog.show()
    }

    private fun shareInstalledSuite() {
        val arabic = SahlUi.isArabic(this)
        val text = BatchInstallQueue.buildInstalledSuiteExport(visibleEntries(), arabic)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.app_name))
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.audit_export_suite))) }
    }

    private fun showInstallAppsSheet(title: String, subtitle: String, eligible: List<AppEntryState>) {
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

        body.addView(SahlUi.label(this, title, p, 19f, bold = true))
        body.addView(SahlUi.label(this, subtitle, p, 13f, color = p.muted).apply {
            setPadding(0, dp(4), 0, dp(10))
        })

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

        startBtn = SahlUi.pillButton(this, "", primary = true, p = p) {
            val chosen = eligible.filter { it.app.packageName in selected }
            if (chosen.isNotEmpty()) {
                dialog.dismiss()
                val queueItems = chosen.mapNotNull { s ->
                    s.release?.let { InstallQueueController.QueueItem(s.app, it, isUpdate = false) }
                }
                requestQueueOrPermission(queueItems, BatchMode.INSTALL)
            }
        }.apply {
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
            imageTintList = ColorStateList.valueOf(p.green)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(10) }
        })
        body.addView(SahlUi.label(this, getString(R.string.perm_install_title), p, 19f, bold = true))
        body.addView(SahlUi.label(this, getString(R.string.perm_install_body), p, 13.5f, color = p.muted).apply {
            setPadding(0, dp(6), 0, dp(18))
        })

        body.addView(SahlUi.pillButton(this, getString(R.string.perm_install_grant), primary = true, p = p) {
            dialog.dismiss()
            pendingInstallRequest = pending
            ApkDownloaderAndInstaller.openInstallPermissionSettings(this)
        }.apply {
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

    // =========================================================================
    // Unified Live Queue Execution (Download + SHA/Key Verify + PackageInstaller)
    // =========================================================================

    private fun requestQueueOrPermission(items: List<InstallQueueController.QueueItem>, mode: BatchMode) {
        if (items.isEmpty()) return
        if (!ApkDownloaderAndInstaller.canRequestInstalls(this)) {
            showInstallPermissionSheet(PendingInstallAction.Enqueue(items, mode))
            return
        }
        enqueueAndProcess(items, mode)
    }

    private fun enqueueAndProcess(items: List<InstallQueueController.QueueItem>, mode: BatchMode) {
        val wasRunning = queueController.snapshot().isRunning
        val added = queueController.enqueue(items, mode)
        if (added == 0) return

        showQueueSummary = false
        val arabic = SahlUi.isArabic(this)
        for (item in items) {
            entries[item.app.packageName]?.let { cur ->
                if (cur.downloadProgress == null) {
                    entries[item.app.packageName] = cur.copy(downloadProgress = DownloadProgress(DownloadPhase.QUEUED))
                }
            }
        }
        if (wasRunning && items.size == 1) {
            Toast.makeText(
                this,
                getString(R.string.added_to_queue, items.first().app.displayName(arabic)),
                Toast.LENGTH_SHORT,
            ).show()
        }
        renderQueueDock()
        renderCurrentTab()

        if (queueWorkerRunning.compareAndSet(false, true)) {
            queueExecutor.execute { drainQueueLoop() }
        }
    }

    private fun drainQueueLoop() {
        try {
            val strictSha = SahlUi.strictShaRequired(this)
            while (true) {
                val next = queueController.pollNext() ?: break
                val app = next.app
                val resolvedRelease = GitHubReleaseClient.ensureExpectedSha256(this, next.release)

                val initialProg = DownloadProgress(DownloadPhase.DOWNLOADING, percent = 0)
                queueController.updateActiveProgress(initialProg)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = initialProg) }
                    renderQueueDock()
                    renderCurrentTab()
                }

                val dl = ApkDownloaderAndInstaller.downloadAndVerify(
                    context = this,
                    app = app,
                    release = resolvedRelease,
                    strictShaRequired = strictSha,
                    isCancelled = { queueController.isActiveCancelled() },
                    onProgress = { prog ->
                        queueController.updateActiveProgress(prog)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = prog) }
                            // In-place update across every visible card for this app (e.g. Updates + Recently Released)
                            cardHolders[app.packageName]?.forEach { holder -> bindCardProgress(holder, prog) }
                            renderQueueDock()
                        }
                    },
                )

                if (!dl.success || dl.apkFile == null) {
                    ApkDownloaderAndInstaller.cleanupApkForApp(this, app.id)
                    val wasCancelled = dl.error is ApkDownloaderAndInstaller.VerifyError.Cancelled
                    val errText = if (wasCancelled) getString(R.string.download_cancelled) else verifyErrorText(dl.error)
                    queueController.finishActive(succeeded = false, cancelled = wasCancelled, errorMessage = errText)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = null) }
                        if (!wasCancelled) Toast.makeText(this, errText, Toast.LENGTH_LONG).show()
                        renderQueueDock()
                        renderCurrentTab()
                    }
                    continue
                }

                val installingProg = DownloadProgress(DownloadPhase.INSTALLING, percent = 100)
                queueController.updateActiveProgress(installingProg)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = installingProg) }
                    cardHolders[app.packageName]?.forEach { holder -> bindCardProgress(holder, installingProg) }
                    renderQueueDock()
                    val msg = if (dl.shaVerified) {
                        getString(R.string.verified_sha_and_sig)
                    } else {
                        getString(R.string.verified_sig_only)
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }

                val installRes = ApkDownloaderAndInstaller.installViaPackageInstallerBlocking(
                    activity = this,
                    app = app,
                    apkFile = dl.apkFile,
                    isUpdate = next.isUpdate,
                )
                ApkDownloaderAndInstaller.cleanupApkFile(dl.apkFile)

                when (installRes) {
                    is ApkDownloaderAndInstaller.SessionInstallResult.Success -> {
                        queueController.finishActive(succeeded = true)
                    }
                    is ApkDownloaderAndInstaller.SessionInstallResult.Cancelled -> {
                        queueController.finishActive(succeeded = false, cancelled = true, errorMessage = installRes.message)
                    }
                    is ApkDownloaderAndInstaller.SessionInstallResult.Failed -> {
                        queueController.finishActive(succeeded = false, errorMessage = installRes.message)
                    }
                }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    iconCache.remove(app.packageName)
                    entries[app.packageName]?.let { entries[app.packageName] = it.copy(downloadProgress = null) }
                    if (installRes is ApkDownloaderAndInstaller.SessionInstallResult.Failed && !installRes.message.isNullOrBlank()) {
                        Toast.makeText(this, installRes.message, Toast.LENGTH_LONG).show()
                    }
                    refreshInstalledOnly()
                }
            }
        } finally {
            queueWorkerRunning.set(false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val snap = queueController.snapshot()
                // Only show summary banner for multi-item batches or failures
                showQueueSummary = snap.totalInSession > 1 || snap.failedItems.isNotEmpty()
                renderAll()
            }
        }
    }

    private fun verifyErrorText(error: ApkDownloaderAndInstaller.VerifyError?): String = when (error) {
        is ApkDownloaderAndInstaller.VerifyError.ShaMismatch -> getString(R.string.err_sha_mismatch)
        is ApkDownloaderAndInstaller.VerifyError.ShaRequired -> getString(R.string.err_sha_required)
        is ApkDownloaderAndInstaller.VerifyError.SignatureMismatch -> getString(R.string.err_sig_mismatch)
        is ApkDownloaderAndInstaller.VerifyError.PackageMismatch -> getString(R.string.err_pkg_mismatch)
        is ApkDownloaderAndInstaller.VerifyError.Cancelled -> getString(R.string.download_cancelled)
        is ApkDownloaderAndInstaller.VerifyError.DownloadFailed -> getString(R.string.err_download_failed, error.reason)
        null -> getString(R.string.err_download_failed, "Unknown error")
    }
}
