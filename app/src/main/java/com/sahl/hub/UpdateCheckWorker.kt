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

    internal fun buildConstraints(wifiOnly: Boolean): Constraints {
        val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        return Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .setRequiresBatteryNotLow(true)
            .build()
    }

    internal fun normalizeIntervalHours(hours: Long): Long = when (hours) {
        SahlUi.INTERVAL_OFF -> SahlUi.INTERVAL_OFF
        SahlUi.INTERVAL_12H -> SahlUi.INTERVAL_12H
        SahlUi.INTERVAL_WEEKLY -> SahlUi.INTERVAL_WEEKLY
        else -> SahlUi.INTERVAL_24H
    }

    fun syncSchedule(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        val intervalHours = normalizeIntervalHours(SahlUi.bgIntervalHours(context))
        if (intervalHours <= 0L) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }

        val constraints = buildConstraints(SahlUi.wifiOnly(context))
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
    const val EXTRA_OPEN_TAB = "open_tab"
    const val TAB_UPDATES = "updates"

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

    fun clearNotification(context: Context) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
        }
        SahlUi.prefs(context).edit().remove(PREF_NOTIFIED_STAMP).apply()
    }

    fun notifyUpdates(context: Context, updates: List<AppEntryState>) {
        if (updates.isEmpty()) {
            clearNotification(context)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        // Deduplicate so the user is not repeatedly notified for the exact same version set
        val stamp = updates.sortedBy { it.app.packageName }
            .joinToString("|") { "${it.app.packageName}:${it.release?.tagName}" }
        val prefs = SahlUi.prefs(context)
        if (prefs.getString(PREF_NOTIFIED_STAMP, null) == stamp) {
            return
        }

        val localized = SahlUi.localize(context)
        val arabic = SahlUi.isArabic(localized)
        ensureChannel(localized)

        val presentation = if (updates.size == 1) {
            val item = updates.first()
            val name = item.app.displayName(arabic)
            val tag = NumeralFormatter.format(
                localized,
                item.release?.tagName?.let(VersionComparator::formatTagDisplay).orEmpty(),
            )
            SahlNotif.UpdatePresentation(
                kicker = localized.getString(R.string.app_name),
                badge = tag,
                title = localized.getString(R.string.notif_title_single, name),
                subtitle = localized.getString(R.string.notif_body_single, tag),
            )
        } else {
            val countFormatted = NumeralFormatter.formatInt(localized, updates.size)
            val names = updates.joinToString(" · ") { it.app.displayName(arabic) }
            SahlNotif.UpdatePresentation(
                kicker = localized.getString(R.string.app_name),
                badge = countFormatted,
                title = localized.getString(R.string.notif_title_multi, countFormatted),
                subtitle = localized.getString(R.string.notif_body_multi, names),
            )
        }

        val intent = Intent(localized, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_TAB, TAB_UPDATES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            localized,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun baseBuilder(): Notification.Builder =
            if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(localized, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(localized)
            }
                .setAutoCancel(true)
                .setContentIntent(pi)

        val nm = localized.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        SahlNotif.notifySafe(
            nm = nm,
            id = NOTIF_ID,
            decorated = { SahlNotif.applyEmeraldGoldCard(localized, baseBuilder(), presentation).build() },
            fallback = { SahlNotif.applyFallback(baseBuilder(), presentation).build() },
        )
        prefs.edit().putString(PREF_NOTIFIED_STAMP, stamp).apply()
    }
}

class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {

    companion object {
        /**
         * Battery-safe background filter: only checks currently installed Sahl apps (skipping
         * uninstalled catalog apps in the background to cut network & CPU work by ~70-80%).
         */
        internal fun filterInstalledForBackground(
            apps: List<CatalogApp>,
            resolveInstalled: (String) -> InstalledInfo,
        ): List<Pair<CatalogApp, InstalledInfo>> {
            val result = ArrayList<Pair<CatalogApp, InstalledInfo>>()
            for (app in apps) {
                val info = resolveInstalled(app.packageName)
                if (info.isInstalled) {
                    result.add(app to info)
                }
            }
            return result
        }

        /**
         * Avoids dismissing an existing valid update notification when background checks fail
         * transiently (e.g. offline/DNS failure) with zero successful checks.
         */
        internal fun shouldClearNotification(
            updatesEmpty: Boolean,
            okCount: Int,
            errorCount: Int,
        ): Boolean = updatesEmpty && (okCount > 0 || errorCount == 0)
    }

    override fun doWork(): Result {
        val ctx = applicationContext
        val baseCatalog = CatalogRepository.syncRemote(ctx)
        val unionInstalled = ApkDownloaderAndInstaller.queryUnionInstalledPackages(ctx)
        val unionSuffixMap = ApkDownloaderAndInstaller.buildUnionSuffixMap(unionInstalled)
        val discovered = GitHubRepoDiscovery.syncDiscoveredRepos(ctx).repos
        val mergedApps = GitHubRepoDiscovery.mergeWithCatalog(baseCatalog.apps, discovered, unionSuffixMap)

        val installedTargets = filterInstalledForBackground(mergedApps) { pkg ->
            ApkDownloaderAndInstaller.getInstalledInfo(ctx, pkg, unionInstalled)
        }

        val cachedMap = GitHubReleaseClient.loadCachedReleases(ctx).toMutableMap()
        val updates = ArrayList<AppEntryState>()
        var okCount = 0
        var errorCount = 0

        for ((app, installed) in installedTargets) {
            val outcome = GitHubReleaseClient.fetchLatestRelease(ctx, app, cachedMap[app.repo])
            when (outcome.status) {
                CheckStatus.OK, CheckStatus.NO_RELEASE -> okCount++
                CheckStatus.ERROR -> errorCount++
                else -> Unit
            }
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
        } else if (shouldClearNotification(updatesEmpty = true, okCount = okCount, errorCount = errorCount)) {
            UpdateNotifier.clearNotification(ctx)
        }
        return Result.success()
    }
}
