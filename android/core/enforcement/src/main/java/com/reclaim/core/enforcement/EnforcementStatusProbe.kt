package com.reclaim.core.enforcement

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import com.reclaim.core.enforcement.service.ReclaimAccessibilityService
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One place that knows what each enforcement mechanism needs and how to ask for it.
 *
 * Every screen shows the same truth from here rather than probing permissions itself, so the app can
 * never claim to be enforcing while a required switch is off. The intents all land on the specific
 * settings page for this app: the alternative is sending someone to a search field in Settings, which
 * is how wellbeing apps lose people at the worst moment.
 */
data class EnforcementHealth(
    val usageAccess: Boolean,
    val overlay: Boolean,
    val accessibility: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val serviceRunning: Boolean,
    val notifications: Boolean,
    val lastCollectedAtWallMillis: Long?,
) {
    /** Minutes can be counted and the day can be pinned, so the ledger is trustworthy. */
    val canTrack: Boolean get() = usageAccess

    /** A wall can actually be drawn over another app. */
    val canBlock: Boolean get() = usageAccess && overlay && accessibility

    val weakestLink: String?
        get() = when {
            !usageAccess -> "usage access"
            !overlay -> "display over other apps"
            !accessibility -> "accessibility"
            !serviceRunning -> "enforcement service"
            else -> null
        }
}

@Singleton
class EnforcementStatusProbe @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
) {

    fun hasUsageAccess(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager ?: return false
        val mode = appOps.unsafeCheckOpNoThrow(
            android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(),
            context.packageName,
        )
        return mode == android.app.AppOpsManager.MODE_ALLOWED
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    /**
     * Reads the enabled-services list instead of trusting our own service being bound: a user can flip
     * the switch in Settings and the process may never be told, which would leave the UI lying.
     */
    fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val ours = ComponentName(context, ReclaimAccessibilityService::class.java)
        return enabled.split(':').any { entry ->
            val component = ComponentName.unflattenFromString(entry.trim())
            component != null && component == ours
        }
    }

    /**
     * Notifications are the fallback wall: without them a spent allowance produces nothing at all when
     * the overlay permission is off, and Android 13 will not let the app post until asked.
     */
    fun notificationsGranted(): Boolean =
        android.os.Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    val serviceRunning: Boolean get() = EnforcementRuntime.serviceIsRunning

    fun snapshot(lastCollectedAtWallMillis: Long?): EnforcementHealth = EnforcementHealth(
        usageAccess = hasUsageAccess(),
        overlay = canDrawOverlays(),
        accessibility = isAccessibilityEnabled(),
        ignoringBatteryOptimizations = isIgnoringBatteryOptimizations(),
        serviceRunning = EnforcementRuntime.serviceIsRunning,
        notifications = notificationsGranted(),
        lastCollectedAtWallMillis = lastCollectedAtWallMillis,
    )

    fun usageAccessSettings(): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun overlaySettings(): Intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun accessibilitySettings(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun batterySettings(): Intent = Intent(
        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Cross-process-ish flag kept in one place: the service sets it, the probe reads it.
 *
 * `ActivityManager.getRunningServices` is no longer a usable answer for own-process checks on recent
 * Android, and a lifecycle callback owned by the service is both cheaper and honest about what it
 * reports — it says "this process started the loop", not "Android agrees the loop is running".
 */
object EnforcementRuntime {
    @Volatile
    var serviceIsRunning: Boolean = false

    /**
     * Whether one of Reclaim's own screens is actually on screen.
     *
     * The accessibility service also reports window changes caused by *our own overlay*, which arrive as
     * `com.reclaim.debug` coming to the foreground. Treating those as real would hide the wall the moment
     * it is drawn and turn the loop into a flicker. Only the activity lifecycle can answer this honestly.
     */
    @Volatile
    var reclaimUiVisible: Boolean = false
}
