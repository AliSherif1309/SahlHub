package com.sahl.hub

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

class SettingsActivity : SahlActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(16), dp(8))
        }
        topBar.addView(SahlUi.iconButton(this, R.drawable.ic_back, getString(R.string.back), p, p.ink) { finish() })
        topBar.addView(SahlUi.label(this, getString(R.string.settings), p, 20f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) }
        })
        root.addView(topBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(28))
        }

        fun sectionHeader(title: String) {
            body.addView(SahlUi.label(this, title, p, 12.5f, bold = true, color = p.green).apply {
                setPadding(dp(4), dp(14), dp(4), dp(8))
            })
        }

        fun cardGroup(vararg rows: View) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.shape(p.surface, dp(18), dp(1), p.ring)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
            }
            rows.forEachIndexed { idx, row ->
                card.addView(row)
                if (idx < rows.lastIndex) {
                    card.addView(View(this).apply {
                        setBackgroundColor(p.ring)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
                            marginStart = dp(16)
                            marginEnd = dp(16)
                        }
                    })
                }
            }
            body.addView(card)
        }

        fun clickRow(title: String, subtitle: String, onClick: () -> Unit): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = SahlUi.ripple(null, p.green, dp(14))
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                addView(SahlUi.label(context, title, p, 15f, bold = true))
                if (subtitle.isNotBlank()) {
                    addView(SahlUi.label(context, subtitle, p, 12.5f, color = p.muted).apply {
                        setPadding(0, dp(2), 0, 0)
                    })
                }
            }

        fun pillToggleRow(
            title: String,
            subtitle: String,
            initial: Boolean,
            onToggle: (Boolean) -> Unit,
        ): LinearLayout {
            val toggle = SahlUi.PillToggle(this, p, initial, onToggle).apply {
                contentDescription = title
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(14), dp(12))
                background = SahlUi.ripple(null, p.green, dp(14))
                isClickable = true
                isFocusable = true
                setOnClickListener { toggle.setChecked(!toggle.checked, notify = true) }

                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(12) }
                    addView(SahlUi.label(context, title, p, 15f, bold = true))
                    if (subtitle.isNotBlank()) {
                        addView(SahlUi.label(context, subtitle, p, 12.5f, color = p.muted).apply {
                            setPadding(0, dp(2), 0, 0)
                        })
                    }
                }
                addView(col)
                addView(toggle)
            }
        }

        // Section 1: Appearance, Language & Numerals
        sectionHeader(getString(R.string.settings_appearance))
        val langLabel = when (SahlUi.langPref(this)) {
            "en" -> getString(R.string.lang_en)
            "ar" -> getString(R.string.lang_ar)
            else -> getString(R.string.lang_system)
        }
        val themeLabel = when (SahlUi.themePref(this)) {
            "light" -> getString(R.string.theme_light)
            "dark" -> getString(R.string.theme_dark)
            else -> getString(R.string.theme_system)
        }
        val numeralLabel = when (SahlUi.numeralPref(this)) {
            "arabic" -> getString(R.string.numerals_arabic)
            "western" -> getString(R.string.numerals_western)
            else -> getString(R.string.numerals_auto)
        }
        cardGroup(
            clickRow(getString(R.string.settings_language), langLabel) {
                showChoiceDialog(
                    title = getString(R.string.settings_language),
                    options = listOf(
                        "system" to getString(R.string.lang_system),
                        "en" to getString(R.string.lang_en),
                        "ar" to getString(R.string.lang_ar),
                    ),
                    selected = SahlUi.langPref(this),
                ) { chosen ->
                    SahlUi.setLangPref(this, chosen)
                    recreate()
                }
            },
            clickRow(getString(R.string.settings_theme), themeLabel) {
                showChoiceDialog(
                    title = getString(R.string.settings_theme),
                    options = listOf(
                        "system" to getString(R.string.theme_system),
                        "light" to getString(R.string.theme_light),
                        "dark" to getString(R.string.theme_dark),
                    ),
                    selected = SahlUi.themePref(this),
                ) { chosen ->
                    SahlUi.setThemePref(this, chosen)
                    recreate()
                }
            },
            clickRow(getString(R.string.settings_numerals), numeralLabel) {
                showChoiceDialog(
                    title = getString(R.string.settings_numerals),
                    options = listOf(
                        "auto" to getString(R.string.numerals_auto),
                        "arabic" to getString(R.string.numerals_arabic),
                        "western" to getString(R.string.numerals_western),
                    ),
                    selected = SahlUi.numeralPref(this),
                ) { chosen ->
                    SahlUi.setNumeralPref(this, chosen)
                    recreate()
                }
            },
        )

        // Section 2: Battery-Safe Background Update Checks
        sectionHeader(getString(R.string.settings_updates))
        val intervalHours = UpdateScheduler.normalizeIntervalHours(SahlUi.bgIntervalHours(this))
        val intervalLabel = when (intervalHours) {
            SahlUi.INTERVAL_OFF -> getString(R.string.interval_off)
            SahlUi.INTERVAL_12H -> getString(R.string.interval_12h)
            SahlUi.INTERVAL_WEEKLY -> getString(R.string.interval_weekly)
            else -> getString(R.string.interval_24h)
        }
        cardGroup(
            clickRow(
                getString(R.string.settings_bg_interval),
                "$intervalLabel · ${getString(R.string.settings_bg_sub)}",
            ) {
                showChoiceDialog(
                    title = getString(R.string.settings_bg_interval),
                    options = listOf(
                        SahlUi.INTERVAL_OFF.toString() to getString(R.string.interval_off),
                        SahlUi.INTERVAL_12H.toString() to getString(R.string.interval_12h),
                        SahlUi.INTERVAL_24H.toString() to getString(R.string.interval_24h),
                        SahlUi.INTERVAL_WEEKLY.toString() to getString(R.string.interval_weekly),
                    ),
                    selected = intervalHours.toString(),
                ) { chosen ->
                    val hours = chosen.toLongOrNull() ?: SahlUi.INTERVAL_24H
                    SahlUi.setBgIntervalHours(this, hours)
                    if (hours > 0L && Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 102)
                    }
                    UpdateScheduler.syncSchedule(this)
                    recreate()
                }
            },
            pillToggleRow(
                getString(R.string.settings_wifi_only),
                getString(R.string.settings_wifi_only_sub),
                SahlUi.wifiOnly(this),
            ) { wifiOnly ->
                SahlUi.setWifiOnly(this, wifiOnly)
                UpdateScheduler.syncSchedule(this)
            },
        )

        // Section 3: Verification, Catalog & Live Diagnostics
        sectionHeader(getString(R.string.settings_security))
        val currentToken = SahlUi.githubToken(this)
        val rl = GitHubReleaseClient.lastRateLimit
        val quotaSuffix = when {
            rl.usedWebFallback -> " · ${getString(R.string.audit_api_fallback)}"
            rl.limit > 0 -> " · ${NumeralFormatter.format(this, getString(R.string.audit_api_quota_val, rl.remaining, rl.limit))}"
            else -> ""
        }
        val tokenStatus = if (currentToken.isNotBlank()) {
            "••••${currentToken.takeLast(4)}$quotaSuffix"
        } else {
            "${getString(R.string.settings_github_token_sub)}$quotaSuffix"
        }
        val cacheBytes = ApkDownloaderAndInstaller.calculateCacheSizeBytes(this)
        val cacheSizeText = SahlUi.formatSize(this, cacheBytes).ifBlank { NumeralFormatter.format(this, "0 KB") }

        cardGroup(
            pillToggleRow(
                getString(R.string.settings_strict_sha),
                getString(R.string.settings_strict_sha_sub),
                SahlUi.strictShaRequired(this),
            ) { strict ->
                SahlUi.setStrictShaRequired(this, strict)
            },
            pillToggleRow(
                getString(R.string.settings_remote_catalog),
                getString(R.string.settings_remote_catalog_sub),
                SahlUi.remoteCatalogEnabled(this),
            ) { enabled ->
                SahlUi.setRemoteCatalogEnabled(this, enabled)
            },
            clickRow(getString(R.string.settings_github_token), tokenStatus) {
                showTokenDialog()
            },
            clickRow(
                getString(R.string.settings_clear_cache),
                getString(R.string.settings_clear_cache_sub, cacheSizeText),
            ) {
                ApkDownloaderAndInstaller.cleanCachedApks(this)
                GitHubReleaseClient.clearCache(this)
                GitHubRepoDiscovery.clearCache(this)
                CatalogRepository.clearRemoteCache(this)
                Toast.makeText(this, getString(R.string.cache_cleared), Toast.LENGTH_SHORT).show()
                recreate()
            },
        )

        // Section 4: About & Pinned Fingerprint
        sectionHeader(getString(R.string.settings_about))
        val aboutRow = clickRow(
            NumeralFormatter.format(this, getString(R.string.settings_about_sub, BuildConfig.VERSION_NAME)),
            CatalogRepository.PINNED_SIGNING_CERT_SHA256,
        ) {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("CN=Sahl Apps SHA-256", CatalogRepository.PINNED_SIGNING_CERT_SHA256))
            Toast.makeText(this, getString(R.string.copied), Toast.LENGTH_SHORT).show()
        }
        (aboutRow.getChildAt(1) as? android.widget.TextView)?.apply {
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
        }
        cardGroup(aboutRow)

        scroll.addView(body)
        root.addView(scroll)
        setRoot(root)
    }

    private fun showChoiceDialog(
        title: String,
        options: List<Pair<String, String>>,
        selected: String,
        onSelected: (String) -> Unit,
    ) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(SahlUi.label(this, title, p, 18f, bold = true).apply {
            setPadding(0, 0, 0, dp(10))
        })
        lateinit var dialog: android.app.Dialog
        for ((key, label) in options) {
            val isSel = key == selected
            val row = SahlUi.label(this, label, p, 15f, bold = isSel, color = if (isSel) p.green else p.ink).apply {
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = SahlUi.ripple(
                    if (isSel) SahlUi.shape(p.greenSoft, dp(12)) else null,
                    p.green,
                    dp(12),
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    onSelected(key)
                }
            }
            box.addView(row)
        }
        dialog = SahlUi.styledDialog(this, p, box)
        dialog.show()
    }

    private fun showTokenDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(SahlUi.label(this, getString(R.string.settings_github_token), p, 18f, bold = true))
        box.addView(SahlUi.label(this, getString(R.string.settings_github_token_sub), p, 12.5f, color = p.muted).apply {
            setPadding(0, dp(4), 0, dp(12))
        })

        val input = EditText(this).apply {
            setText(SahlUi.githubToken(context))
            hint = getString(R.string.settings_token_hint)
            setHintTextColor(p.muted)
            setTextColor(p.ink)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            background = SahlUi.shape(p.surfaceAlt, dp(12), dp(1), p.ring)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(input)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        lateinit var dialog: android.app.Dialog
        btnRow.addView(SahlUi.pillButton(this, getString(R.string.cancel), primary = false, p = p, compact = true) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) }
        })
        btnRow.addView(SahlUi.pillButton(this, getString(R.string.save), primary = true, p = p, compact = true) {
            SahlUi.setGithubToken(this, input.text.toString())
            dialog.dismiss()
            recreate()
        })
        box.addView(btnRow)
        dialog = SahlUi.styledDialog(this, p, box)
        dialog.show()
    }
}
