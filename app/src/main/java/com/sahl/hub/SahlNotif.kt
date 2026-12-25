package com.sahl.hub

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.view.View
import android.widget.RemoteViews

/**
 * Standard Sahl Suite notification card styling matching SahlAdhan / SahlTasks:
 * emerald/gold card (`EMERALD = 0xFF0B5D4B`, `GOLD = 0xFFE2C25B`), `DecoratedCustomViewStyle`,
 * `78x78` pure-white `ic_sahl_notif.xml`, and `notifySafe` fallback.
 */
internal object SahlNotif {
    const val EMERALD = 0xFF0B5D4B.toInt()
    const val GOLD = 0xFFE2C25B.toInt()

    data class UpdatePresentation(
        val kicker: String,
        val badge: String,
        val title: String,
        val subtitle: String,
    )

    fun applyEmeraldGoldCard(
        ctx: Context,
        b: Notification.Builder,
        p: UpdatePresentation,
    ): Notification.Builder {
        b.setSmallIcon(R.drawable.ic_sahl_notif)
            .setColor(EMERALD)
            .setContentTitle(p.title)
            .setContentText(p.subtitle)
        runCatching {
            val compact = buildViews(ctx, R.layout.notif_update_compact, p)
            val expanded = buildViews(ctx, R.layout.notif_update_expanded, p)
            b.setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(compact)
                .setCustomBigContentView(expanded)
        }
        return b
    }

    fun applyFallback(
        b: Notification.Builder,
        p: UpdatePresentation,
    ): Notification.Builder = b
        .setSmallIcon(R.drawable.ic_sahl_notif)
        .setColor(EMERALD)
        .setContentTitle(p.title)
        .setContentText(p.subtitle)
        .setStyle(Notification.BigTextStyle().bigText(p.subtitle))

    private fun buildViews(
        ctx: Context,
        layoutRes: Int,
        p: UpdatePresentation,
    ): RemoteViews {
        val rv = RemoteViews(ctx.packageName, layoutRes)
        rv.setTextViewText(R.id.notif_kicker, p.kicker)
        if (p.badge.isNotBlank()) {
            rv.setViewVisibility(R.id.notif_badge, View.VISIBLE)
            rv.setTextViewText(R.id.notif_badge, p.badge)
        } else {
            rv.setViewVisibility(R.id.notif_badge, View.GONE)
        }
        rv.setTextViewText(R.id.notif_title, p.title)
        rv.setTextViewText(R.id.notif_subtitle, p.subtitle)
        return rv
    }

    fun notifySafe(
        nm: NotificationManager,
        id: Int,
        decorated: () -> Notification,
        fallback: () -> Notification,
    ) {
        val posted = runCatching { nm.notify(id, decorated()) }
        if (posted.isFailure) {
            runCatching { nm.notify(id, fallback()) }
        }
    }
}
