package com.reclaim.core.enforcement

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.reclaim.core.domain.engine.InterventionContext
import com.reclaim.core.domain.engine.InterventionReason
import com.reclaim.core.enforcement.service.EnforcementService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The notification-only half of enforcement.
 *
 * Some people want to be told they are out of minutes rather than have the screen covered — that is
 * [com.reclaim.core.domain.model.InterventionMode.NOTIFY], and it is the fallback when overlay
 * permission has not been granted. Nudges are grouped per app and replace in place, because five
 * notifications about Instagram is not a nudge, it is spam.
 */
@Singleton
class InterventionNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val manager: NotificationManager?
        get() = context.getSystemService(NotificationManager::class.java)

    /** Ids we posted, so stopping the loop cleans up rather than leaving stale alerts. */
    private val posted = mutableSetOf<Int>()

    fun ensureChannels() {
        val nm = manager ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                "Allowance alerts",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Tells you when an allowance runs out. No sound by design."
                enableVibration(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                "Reclaim status",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows that monitoring is running, as Android requires."
            }
        )
    }

    fun nudge(intervention: InterventionContext) {
        ensureChannels()
        val notification = builder(
            channelId = CHANNEL_ALERTS,
            title = "${intervention.label} is out of minutes",
            body = intervention.nudgeBody(),
            // Tapping the alert has to open the offers that unlock *this* app, not the dashboard.
            openTarget = intervention.packageName,
        ).build()
        posted += nudgeId(intervention.packageName)
        manager?.notify(nudgeId(intervention.packageName), notification)
    }

    fun cancel() {
        posted.forEach { manager?.cancel(it) }
        posted.clear()
        manager?.cancel(STATUS_ID)
    }

    /** The ongoing notification the foreground service is required to show. */
    fun serviceNotification(text: String): Notification {
        ensureChannels()
        return builder(
            channelId = CHANNEL_SERVICE,
            title = "Reclaim is monitoring",
            body = text,
        ).setOngoing(true).build()
    }

    private fun builder(channelId: String, title: String, body: String, openTarget: String? = null) =
        Notification.Builder(context, channelId)
        .setSmallIcon(android.R.drawable.ic_popup_reminder)
        .setContentTitle(title)
        .setContentText(body)
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(openAppIntent(openTarget))

    /**
     * One pending intent per target package: two alerts sharing request code 0 would resolve to whichever
     * was built last, and tapping the Instagram alert would open the offers for YouTube.
     */
    private fun openAppIntent(targetKey: String?): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent()
        if (targetKey != null) launch.putExtra(EnforcementService.EXTRA_EARN_TARGET, targetKey)
        return PendingIntent.getActivity(
            context,
            targetKey?.hashCode() ?: 0,
            launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Stable per-package id, so repeat evaluations update one notification instead of stacking. */
    private fun nudgeId(packageName: String): Int = 1_000 + (packageName.hashCode() and 0x3FF)

    private fun InterventionContext.nudgeBody(): String = when (reason) {
        InterventionReason.SCHEDULED_LOCKOUT -> "Locked until the $lockoutLabel window ends."
        InterventionReason.ENTERTAINMENT_CAP_REACHED ->
            "Today's entertainment budget is spent; this app is held for the day."

        InterventionReason.ALLOWANCE_SPENT ->
            if (canEarn) "Over by $overrunMinutes min. Complete a challenge to earn more." else
                "Over by $overrunMinutes min. Earning is paused today."
    }

    private companion object {
        const val CHANNEL_ALERTS = "reclaim.alerts"
        const val CHANNEL_SERVICE = "reclaim.service"
        const val STATUS_ID = 1
    }
}
