package com.sahl.hub

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class SahlHubApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SahlCore.catchCrashes(this)
        UpdateNotifier.ensureChannel(this)
        UpdateScheduler.syncSchedule(this)
    }
}

object SahlCore {
    fun catchCrashes(c: Context) {
        if (Build.FINGERPRINT == "robolectric") return
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
    }

    private class Handler(
        private val app: Context,
        private val prev: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val log = "${app.packageName} v${BuildConfig.VERSION_NAME} (API ${Build.VERSION.SDK_INT})\n" +
                    android.util.Log.getStackTraceString(e).take(8000)
                app.startActivity(
                    Intent(app, SahlCrashActivity::class.java)
                        .putExtra(SahlCrashActivity.EXTRA_LOG, log)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
                android.os.Process.killProcess(android.os.Process.myPid())
                System.exit(10)
            } catch (_: Exception) {
                prev?.uncaughtException(t, e)
            }
        }
    }
}

/**
 * Base Activity for Sahl Hub: applies in-app Arabic/English locale, numeral preference,
 * Sahl Emerald/Gold palette, offline Thmanyah font, edge-to-edge WindowInsets, and system bar contrast.
 */
abstract class SahlActivity : Activity() {
    lateinit var p: SahlUi.Palette
        private set
    private var configStamp = ""
    protected var isRecreatingForConfigChange = false
        private set

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(SahlUi.localize(newBase))
    }

    private fun currentStamp() =
        "${SahlUi.langPref(this)}/${SahlUi.themePref(this)}/${SahlUi.numeralPref(this)}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        p = SahlUi.palette(this)
        configStamp = currentStamp()
        SahlUi.edgeToEdge(this)
        window.setBackgroundDrawable(ColorDrawable(p.bg))
    }

    fun setRoot(root: View) {
        root.layoutDirection = if (SahlUi.isArabic(this)) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setContentView(root)
        SahlUi.applyInsets(root)
        SahlUi.applySystemBarAppearance(this, p)
        SahlUi.applyFont(root)
    }

    override fun onResume() {
        super.onResume()
        if (configStamp != currentStamp()) {
            isRecreatingForConfigChange = true
            recreate()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        recreate()
    }

    fun dp(v: Int): Int = SahlUi.dp(this, v)
}

class SahlCrashActivity : Activity() {
    companion object {
        const val EXTRA_LOG = "crash_log"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = SahlUi.palette(this)
        SahlUi.edgeToEdge(this)
        window.setBackgroundDrawable(ColorDrawable(p.bg))
        val log = intent.getStringExtra(EXTRA_LOG).orEmpty()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (SahlUi.isArabic(context)) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(SahlUi.dp(context, 20), SahlUi.dp(context, 20), SahlUi.dp(context, 20), SahlUi.dp(context, 20))
        }
        root.addView(SahlUi.label(this, getString(R.string.crash_title), p, 20f, bold = true, color = p.red))

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                topMargin = SahlUi.dp(context, 12)
                bottomMargin = SahlUi.dp(context, 12)
            }
            background = SahlUi.shape(p.surface, SahlUi.dp(context, 14), SahlUi.dp(context, 1), p.ring)
            setPadding(SahlUi.dp(context, 12), SahlUi.dp(context, 12), SahlUi.dp(context, 12), SahlUi.dp(context, 12))
        }
        scroll.addView(TextView(this).apply {
            text = log
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(p.ink)
            setTextIsSelectable(true)
        })
        root.addView(scroll)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        row.addView(SahlUi.pillButton(this, getString(R.string.crash_copy), primary = false, p = p) {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SahlHub Crash", log))
            Toast.makeText(this, getString(R.string.copied), Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = SahlUi.dp(context, 10)
            }
        })
        row.addView(SahlUi.pillButton(this, getString(R.string.crash_restart), primary = true, p = p) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
        })
        root.addView(row)

        setContentView(root)
        SahlUi.applyInsets(root)
        SahlUi.applySystemBarAppearance(this, p)
        SahlUi.applyFont(root)
    }
}
