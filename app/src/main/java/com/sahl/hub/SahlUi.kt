package com.sahl.hub

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure-platform Sahl UI design kit aligned with the canonical classic SahlOS palette
 * (`SahlAdhan` & `SahlTasks`): neutral dark-slate charcoal (`#0F1715` / `#18221F` / `#1E2925`),
 * Sahl Emerald (`#1E8A70` dark / `#0B5D4B` light), restrained Sahl Gold (`#E2C25B` / `#D4AF37`),
 * offline `Thmanyah` font (`R.font.thmanyah`), and custom Sahl pill toggles.
 */
object SahlUi {
    const val EMERALD = 0xFF0B5D4B.toInt()
    const val EMERALD_DARK = 0xFF0A2A23.toInt()
    const val EMERALD_DARK_LIGHT = 0xFF073D32.toInt()
    const val EMERALD_DEEP = 0xFF0F1715.toInt()
    const val EMERALD_CARD = 0xFF18221F.toInt()
    const val EMERALD_LIGHT = 0xFF1E8A70.toInt()
    const val GOLD = 0xFFE2C25B.toInt()
    const val GOLD_LIGHT_MODE = 0xFFD4AF37.toInt()

    const val INTERVAL_OFF = 0L
    const val INTERVAL_12H = 12L
    const val INTERVAL_24H = 24L
    const val INTERVAL_WEEKLY = 168L

    private const val PREFS = "sahl_hub_prefs"

    @Volatile
    private var cachedRegular: Typeface? = null
    @Volatile
    private var cachedBold: Typeface? = null

    class Palette(val dark: Boolean) {
        val bg = if (dark) EMERALD_DEEP else 0xFFF7F5EE.toInt()
        val surface = if (dark) EMERALD_CARD else 0xFFFFFFFF.toInt()
        val surfaceAlt = if (dark) 0xFF1E2925.toInt() else 0xFFF9F7F2.toInt()
        val ink = if (dark) 0xFFEDEBE4.toInt() else 0xFF1B2A26.toInt()
        val muted = if (dark) 0xFF9BA8A3.toInt() else 0xFF5E6B66.toInt()
        val ring = if (dark) 0xFF2A3531.toInt() else 0xFFDDD8CC.toInt()
        val green = if (dark) EMERALD_LIGHT else EMERALD
        val greenSoft = if (dark) 0xFF16342A.toInt() else 0xFFE2F2EA.toInt()
        val primaryFill = if (dark) EMERALD_LIGHT else EMERALD
        val switchOffTrack = if (dark) 0xFF2B3A35.toInt() else 0xFFD5DCD9.toInt()
        val gold = if (dark) GOLD else GOLD_LIGHT_MODE
        val goldInk = if (dark) GOLD else 0xFF8A6807.toInt()
        val goldSoft = if (dark) 0xFF3A3015.toInt() else 0xFFFFF4D6.toInt()
        val orange = if (dark) 0xFFE7A15B.toInt() else 0xFFB5621A.toInt()
        val blue = if (dark) 0xFF7FA8E8.toInt() else 0xFF3A6CB5.toInt()
        val red = if (dark) 0xFFEF7B7B.toInt() else 0xFFB23A3A.toInt()
        val redSoft = if (dark) 0xFF3A1D1D.toInt() else 0xFFF8E3E3.toInt()
    }

    // ------------------------------------------------------------------ preferences

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun langPref(c: Context): String = prefs(c).getString("lang", "system") ?: "system"
    fun setLangPref(c: Context, v: String) = prefs(c).edit().putString("lang", v).apply()

    fun themePref(c: Context): String = prefs(c).getString("theme", "system") ?: "system"
    fun setThemePref(c: Context, v: String) = prefs(c).edit().putString("theme", v).apply()

    /** "auto" | "arabic" | "western". */
    fun numeralPref(c: Context): String = prefs(c).getString("numerals", "auto") ?: "auto"
    fun setNumeralPref(c: Context, v: String) = prefs(c).edit().putString("numerals", v).apply()

    /**
     * Background check schedule in hours: 0 (Off), 12 (Every 12h), 24 (Daily - default), 168 (Weekly).
     */
    fun bgIntervalHours(c: Context): Long {
        val p = prefs(c)
        if (!p.contains("bg_interval_hours_v2")) {
            // Migrate legacy v1 toggle if present; default to Daily (24h) for battery safety
            val legacyEnabled = p.getBoolean("bg_enabled", true)
            return if (legacyEnabled) INTERVAL_24H else INTERVAL_OFF
        }
        return p.getLong("bg_interval_hours_v2", INTERVAL_24H)
    }

    fun setBgIntervalHours(c: Context, hours: Long) {
        prefs(c).edit()
            .putLong("bg_interval_hours_v2", hours)
            .putBoolean("bg_enabled", hours > 0L)
            .apply()
    }

    fun bgChecksEnabled(c: Context): Boolean = bgIntervalHours(c) > 0L

    /** Defaults to ON (Wi-Fi Only) for MagicOS battery & mobile-data efficiency. */
    fun wifiOnly(c: Context): Boolean = prefs(c).getBoolean("wifi_only_v2", true)
    fun setWifiOnly(c: Context, v: Boolean) = prefs(c).edit().putBoolean("wifi_only_v2", v).apply()

    fun strictShaRequired(c: Context): Boolean = prefs(c).getBoolean("strict_sha", false)
    fun setStrictShaRequired(c: Context, v: Boolean) = prefs(c).edit().putBoolean("strict_sha", v).apply()

    fun remoteCatalogEnabled(c: Context): Boolean = prefs(c).getBoolean("remote_catalog", true)
    fun setRemoteCatalogEnabled(c: Context, v: Boolean) = prefs(c).edit().putBoolean("remote_catalog", v).apply()

    fun githubToken(c: Context): String = prefs(c).getString("github_token", "") ?: ""
    fun setGithubToken(c: Context, token: String) = prefs(c).edit().putString("github_token", token.trim()).apply()

    fun lastCheckMs(c: Context): Long = prefs(c).getLong("last_check_ms", 0L)
    fun setLastCheckMs(c: Context, ms: Long) = prefs(c).edit().putLong("last_check_ms", ms).apply()

    // ------------------------------------------------------------------ locale, theme & Thmanyah font

    fun localize(base: Context): Context {
        val lang = langPref(base)
        if (lang == "system") return base
        val cfg = Configuration(base.resources.configuration)
        val locale = Locale(lang)
        cfg.setLocale(locale)
        cfg.setLayoutDirection(locale)
        return base.createConfigurationContext(cfg)
    }

    fun isArabic(ctx: Context): Boolean = ctx.resources.configuration.locales[0].language == "ar"

    fun isDark(ctx: Context): Boolean = when (themePref(ctx)) {
        "dark" -> true
        "light" -> false
        else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun palette(ctx: Context): Palette = Palette(isDark(ctx))

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun dpf(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun thmanyah(ctx: Context, bold: Boolean = false): Typeface? = runCatching {
        if (bold) {
            cachedBold ?: ctx.resources.getFont(R.font.thmanyah_bold).also { cachedBold = it }
        } else {
            cachedRegular ?: ctx.resources.getFont(R.font.thmanyah_regular).also { cachedRegular = it }
        }
    }.getOrNull()

    /** Recursively applies offline Thmanyah typography to every non-monospace TextView in [root]. */
    fun applyFont(root: View) {
        val ctx = root.context
        if (root is TextView) {
            if (root.typeface !== Typeface.MONOSPACE) {
                val isBold = root.typeface?.isBold == true
                thmanyah(ctx, bold = isBold)?.let { tf -> root.typeface = tf }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyFont(root.getChildAt(i))
            }
        }
    }

    // ------------------------------------------------------------------ edge-to-edge & insets

    fun edgeToEdge(a: Activity) {
        val w = a.window
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        @Suppress("DEPRECATION")
        run {
            w.statusBarColor = Color.TRANSPARENT
            w.navigationBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= 28) {
            w.attributes = w.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            w.isNavigationBarContrastEnforced = false
        }
    }

    fun applySystemBarAppearance(a: Activity, p: Palette) {
        val light = !p.dark
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            a.window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
        } else {
            @Suppress("DEPRECATION")
            run {
                var f = a.window.decorView.systemUiVisibility
                val bits = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                f = if (light) f or bits else f and bits.inv()
                a.window.decorView.systemUiVisibility = f
            }
        }
    }

    fun applyInsets(view: View) {
        val l = view.paddingLeft
        val t = view.paddingTop
        val r = view.paddingRight
        val b = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.navigationBars()
                )
                val ime = insets.getInsets(WindowInsets.Type.ime())
                v.setPadding(l + bars.left, t + bars.top, r + bars.right, b + maxOf(bars.bottom, ime.bottom))
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    l + insets.systemWindowInsetLeft,
                    t + insets.systemWindowInsetTop,
                    r + insets.systemWindowInsetRight,
                    b + insets.systemWindowInsetBottom,
                )
            }
            insets
        }
        view.requestApplyInsets()
    }

    // ------------------------------------------------------------------ drawables & components

    fun shape(fill: Int, radiusPx: Int, strokePx: Int = 0, stroke: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusPx.toFloat()
            if (strokePx > 0) setStroke(strokePx, stroke)
        }

    fun oval(fill: Int, strokePx: Int = 0, stroke: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokePx > 0) setStroke(strokePx, stroke)
        }

    fun ripple(content: Drawable?, color: Int, radiusPx: Int): Drawable {
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radiusPx.toFloat()
        }
        val rippleColor = Color.argb(48, Color.red(color), Color.green(color), Color.blue(color))
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun parseColor(hex: String, fallback: Int = EMERALD): Int =
        runCatching { Color.parseColor(hex) }.getOrDefault(fallback)

    fun label(
        ctx: Context,
        text: CharSequence,
        p: Palette,
        sizeSp: Float = 14f,
        bold: Boolean = false,
        color: Int = p.ink,
    ): TextView = TextView(ctx).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        typeface = thmanyah(ctx, bold = bold) ?: Typeface.create(typeface, if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(0f, 1.15f)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    fun badge(ctx: Context, text: String, fill: Int, fg: Int, stroke: Int = Color.TRANSPARENT): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = 11.5f
            typeface = thmanyah(ctx, bold = true) ?: Typeface.DEFAULT_BOLD
            setTextColor(fg)
            setPadding(dp(ctx, 9), dp(ctx, 4), dp(ctx, 9), dp(ctx, 4))
            background = shape(fill, dp(ctx, 10), if (stroke != Color.TRANSPARENT) dp(ctx, 1) else 0, stroke)
        }

    fun iconButton(
        ctx: Context,
        res: Int,
        desc: String,
        p: Palette,
        tint: Int = p.ink,
        onClick: () -> Unit,
    ): ImageView = ImageView(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = desc
        background = ripple(null, p.green, dp(ctx, 22))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44))
    }

    fun pillButton(
        ctx: Context,
        text: String,
        primary: Boolean,
        p: Palette,
        fillOverride: Int? = null,
        danger: Boolean = false,
        compact: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val r = dp(ctx, if (compact) 18 else 22)
        val bgFill = fillOverride ?: if (danger) p.red else p.primaryFill
        val fg = when {
            primary -> Color.WHITE
            danger -> p.red
            else -> p.green
        }
        return TextView(ctx).apply {
            this.text = text
            textSize = if (compact) 13f else 14f
            typeface = thmanyah(ctx, bold = true) ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(fg)
            minHeight = dp(ctx, if (compact) 36 else 44)
            setPadding(
                dp(ctx, if (compact) 14 else 18),
                dp(ctx, if (compact) 7 else 10),
                dp(ctx, if (compact) 14 else 18),
                dp(ctx, if (compact) 7 else 10),
            )
            background = ripple(
                if (primary) shape(bgFill, r) else shape(Color.TRANSPARENT, r, dp(ctx, 1), if (danger) p.red else p.ring),
                if (primary) Color.WHITE else fg,
                r,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    /** Custom Sahl pill toggle (zero stock Android Switch). */
    class PillToggle(
        ctx: Context,
        private val p: Palette,
        initial: Boolean,
        private val onToggle: (Boolean) -> Unit,
    ) : FrameLayout(ctx) {
        var checked: Boolean = initial
            private set

        private val trackW = dp(ctx, 50)
        private val trackH = dp(ctx, 28)
        private val thumbSize = dp(ctx, 22)
        private val pad = dp(ctx, 3)

        private val thumb = View(ctx)

        init {
            layoutParams = LinearLayout.LayoutParams(trackW, trackH)
            isClickable = true
            isFocusable = true
            addView(thumb, LayoutParams(thumbSize, thumbSize).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
            })
            renderState(animate = false)
            setOnClickListener {
                setChecked(!checked, notify = true)
            }
        }

        fun setChecked(value: Boolean, notify: Boolean = false) {
            if (checked == value) return
            checked = value
            renderState(animate = true)
            if (notify) onToggle(checked)
        }

        private fun renderState(animate: Boolean) {
            val trackFill = if (checked) p.primaryFill else p.switchOffTrack
            val trackStroke = if (checked) p.gold else p.ring
            val strokePx = if (checked) dpf(context, 1.5f) else dp(context, 1)
            background = shape(trackFill, trackH / 2, strokePx, trackStroke)
            thumb.background = oval(Color.WHITE)
            isSelected = checked

            val rtl = isArabic(context)
            val travel = (trackW - thumbSize - pad * 2).toFloat()
            val targetX = if (checked) {
                if (rtl) pad.toFloat() else (pad + travel)
            } else {
                if (rtl) (pad + travel) else pad.toFloat()
            }
            if (animate) {
                thumb.animate().translationX(targetX).setDuration(140L).start()
            } else {
                thumb.translationX = targetX
            }
        }
    }

    fun chip(
        ctx: Context,
        text: String,
        p: Palette,
        selected: Boolean,
        onClick: () -> Unit,
    ): TextView {
        val r = dp(ctx, 18)
        return TextView(ctx).apply {
            this.text = text
            textSize = 13f
            typeface = thmanyah(ctx, bold = selected) ?: Typeface.create(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) Color.WHITE else p.ink)
            setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8))
            background = ripple(
                if (selected) shape(p.green, r) else shape(p.surface, r, dp(ctx, 1), p.ring),
                if (selected) Color.WHITE else p.green,
                r,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun styledDialog(ctx: Context, p: Palette, content: View): Dialog {
        val d = Dialog(ctx)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (isArabic(ctx)) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = shape(p.surface, dp(ctx, 20), dp(ctx, 1), p.ring)
            setPadding(dp(ctx, 20), dp(ctx, 20), dp(ctx, 20), dp(ctx, 18))
            addView(content)
        }
        applyFont(container)
        val scroll = ScrollView(ctx).apply {
            addView(container)
        }
        d.setContentView(scroll)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((ctx.resources.displayMetrics.widthPixels * 0.92f).toInt(), WRAP_CONTENT)
            if (Build.VERSION.SDK_INT >= 30) {
                decorView.setOnApplyWindowInsetsListener { _, insets ->
                    val bars = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    val ime = insets.getInsets(WindowInsets.Type.ime())
                    scroll.setPadding(
                        bars.left,
                        bars.top,
                        bars.right,
                        maxOf(bars.bottom, ime.bottom),
                    )
                    insets
                }
                decorView.requestApplyInsets()
            }
        }
        return d
    }

    /** Custom Sahl bottom sheet dialog with rounded top corners and subtle drag handle. */
    fun bottomSheetDialog(ctx: Context, p: Palette, content: View): Dialog {
        val d = Dialog(ctx)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (isArabic(ctx)) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            val radii = floatArrayOf(
                dp(ctx, 26).toFloat(), dp(ctx, 26).toFloat(),
                dp(ctx, 26).toFloat(), dp(ctx, 26).toFloat(),
                0f, 0f, 0f, 0f,
            )
            background = GradientDrawable().apply {
                setColor(p.surface)
                cornerRadii = radii
                setStroke(dp(ctx, 1), p.ring)
            }
            setPadding(dp(ctx, 20), dp(ctx, 10), dp(ctx, 20), dp(ctx, 22))
        }

        // Handle bar
        val handle = View(ctx).apply {
            background = shape(p.ring, dp(ctx, 3))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 42), dp(ctx, 4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(ctx, 14)
            }
        }
        outer.addView(handle)

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            addView(content)
        }
        outer.addView(scroll)
        applyFont(outer)

        val maxHeight = (ctx.resources.displayMetrics.heightPixels * 0.86f).toInt()
        var topInsetPx = 0
        val wrapper = FrameLayout(ctx).apply {
            addView(outer, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        d.setContentView(wrapper)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
            attributes = attributes.apply {
                dimAmount = 0.56f
            }
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            if (Build.VERSION.SDK_INT >= 30) {
                decorView.setOnApplyWindowInsetsListener { _, insets ->
                    val bars = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    val ime = insets.getInsets(WindowInsets.Type.ime())
                    topInsetPx = bars.top
                    wrapper.setPadding(0, bars.top, 0, 0)
                    outer.setPadding(
                        dp(ctx, 20) + bars.left,
                        dp(ctx, 10),
                        dp(ctx, 20) + bars.right,
                        dp(ctx, 22) + maxOf(bars.bottom, ime.bottom),
                    )
                    insets
                }
                decorView.requestApplyInsets()
            }
        }
        wrapper.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val effectiveMax = (maxHeight - topInsetPx).coerceAtLeast(dp(ctx, 260))
            if (outer.height > effectiveMax) {
                val lp = scroll.layoutParams
                lp.height = (effectiveMax - dp(ctx, 56)).coerceAtLeast(dp(ctx, 220))
                scroll.layoutParams = lp
            }
        }
        return d
    }

    /** Custom Sahl rounded checkbox (zero stock CheckBox widget). */
    class CustomCheckbox(
        ctx: Context,
        private val p: Palette,
        initial: Boolean,
        private val onChange: (Boolean) -> Unit,
    ) : FrameLayout(ctx) {
        var checked: Boolean = initial
            private set

        private val size = dp(ctx, 24)
        private val icon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_check)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(dp(ctx, 16), dp(ctx, 16), Gravity.CENTER)
        }

        init {
            layoutParams = LinearLayout.LayoutParams(size, size)
            isClickable = true
            isFocusable = true
            addView(icon)
            render()
            setOnClickListener { setChecked(!checked, notify = true) }
        }

        fun setChecked(value: Boolean, notify: Boolean = false) {
            if (checked == value) return
            checked = value
            render()
            if (notify) onChange(checked)
        }

        private fun render() {
            val r = dp(context, 7)
            isSelected = checked
            if (checked) {
                background = shape(p.primaryFill, r, dpf(context, 1.3f), p.gold)
                icon.imageTintList = ColorStateList.valueOf(Color.WHITE)
                icon.visibility = View.VISIBLE
            } else {
                background = shape(Color.TRANSPARENT, r, dp(context, 2), p.muted)
                icon.visibility = View.GONE
            }
        }
    }

    fun formatSize(ctx: Context, bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val raw = when {
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
        return NumeralFormatter.format(ctx, raw)
    }

    fun formatTimestamp(ctx: Context, ms: Long): String {
        if (ms <= 0L) return ctx.getString(R.string.never)
        val loc = ctx.resources.configuration.locales[0] ?: Locale.getDefault()
        val z = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        return NumeralFormatter.format(ctx, z.format(DateTimeFormatter.ofPattern("d MMM, HH:mm", loc)))
    }

    fun formatIsoDate(ctx: Context, iso: String): String {
        if (iso.isBlank()) return ""
        val raw = runCatching {
            val loc = ctx.resources.configuration.locales[0] ?: Locale.getDefault()
            val z = Instant.parse(iso).atZone(ZoneId.systemDefault())
            z.format(DateTimeFormatter.ofPattern("d MMM yyyy", loc))
        }.getOrElse { iso.take(10) }
        return NumeralFormatter.format(ctx, raw)
    }
}
