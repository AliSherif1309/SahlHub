package com.sahl.hub

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

object UpdateScheduler {
    private const val WORK_NAME = "sahl_hub_periodic_update_check"

    fun syncSchedule(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (!SahlUi.bgChecksEnabled(context)) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val intervalHours = SahlUi.bgIntervalHours(context).coerceAtLeast(6L)
        val networkType = if (SahlUi.wifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .build()

        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(intervalHours, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        wm.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}

object UpdateNotifier {
    const val CHANNEL_ID = "sahl_updates"
    private const val NOTIF_ID = 7001
    private const val PREF_NOTIFIED_STAMP = "last_notified_updates"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notif_channel_desc)
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun notifyUpdates(context: Context, updates: List<AppEntryState>) {
        if (updates.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        // Deduplicate so the user is not repeatedly notified for the exact same set of updates
        val stamp = updates.sortedBy { it.app.packageName }
            .joinToString("|") { "${it.app.packageName}:${it.release?.tagName}" }
        val prefs = SahlUi.prefs(context)
        if (prefs.getString(PREF_NOTIFIED_STAMP, null) == stamp) {
            return
        }

        val localized = SahlUi.localize(context)
        val arabic = SahlUi.isArabic(localized)
        ensureChannel(localized)

        val (title, body) = if (updates.size == 1) {
            val item = updates.first()
            val name = item.app.displayName(arabic)
            val tag = item.release?.tagName?.let(VersionComparator::formatTagDisplay).orEmpty()
            localized.getString(R.string.notif_title_single, name) to
                localized.getString(R.string.notif_body_single, tag)
        } else {
            val names = updates.joinToString(" · ") { it.app.displayName(arabic) }
            localized.getString(R.string.notif_title_multi, updates.size) to
                localized.getString(R.string.notif_body_multi, names)
        }

        val intent = Intent(localized, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(
            localized,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(localized, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(localized)
        }

        val notification = builder
            .setSmallIcon(R.drawable.ic_verified)
            .setColor(SahlUi.EMERALD)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        val nm = localized.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, notification)
        prefs.edit().putString(PREF_NOTIFIED_STAMP, stamp).apply()
    }
}

class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        val catalog = CatalogRepository.syncRemote(ctx)
        val cachedMap = GitHubReleaseClient.loadCachedReleases(ctx).toMutableMap()
        val updates = ArrayList<AppEntryState>()

        for (app in catalog.apps) {
            val installed = ApkDownloaderAndInstaller.getInstalledInfo(ctx, app.packageName)
            if (!installed.isInstalled) continue

            val outcome = GitHubReleaseClient.fetchLatestRelease(ctx, app, cachedMap[app.repo])
            val release = outcome.release
            if (release != null) {
                cachedMap[app.repo] = release
                val entry = AppEntryState(app = app, installed = installed, release = release, status = outcome.status)
                if (entry.hasUpdate) {
                    updates.add(entry)
                }
            }
        }

        GitHubReleaseClient.saveCachedReleases(ctx, cachedMap)
        SahlUi.setLastCheckMs(ctx, System.currentTimeMillis())

        if (updates.isNotEmpty()) {
            UpdateNotifier.notifyUpdates(ctx, updates)
        }
        return Result.success()
    }
}
