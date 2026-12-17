package com.reclaim.core.enforcement.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.reclaim.core.enforcement.EnforcementEngine
import com.reclaim.core.enforcement.EnforcementLog
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The real-time "which app is on screen" detector.
 *
 * This exists because `UsageStatsManager` is a *history* API: the system flushes usage to it with
 * delays of minutes, so polling it cannot catch the moment someone opens Instagram past their
 * allowance. Window-state events can. The two are not redundant — usage stats remain the authoritative
 * ledger for minutes, and this service only ever says "look at package X now", which is exactly the
 * distinction documented in `docs/ENFORCEMENT.md`.
 *
 * Nothing is read from the window content, and nothing is stored from these events: the service has no
 * database handle at all beyond what the engine writes as an audit line.
 */
@AndroidEntryPoint
class ReclaimAccessibilityService : AccessibilityService() {

    @Inject lateinit var engine: EnforcementEngine

    private val labelCache = HashMap<String, String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        // The overlay window needs a service of its own; starting it here is also the recovery path for
        // a process the system killed while the user kept using the phone.
        EnforcementLog.decision("accessibility connected — starting enforcement service")
        EnforcementService.start(applicationContext)
        engine.start()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val packageName = event.packageName?.toString() ?: return
        if (!isInteractiveWindow(event)) return
        engine.onForegroundPackage(packageName, labelFor(packageName))
    }

    /**
     * Ignores windows the user cannot be "on" — the shade, the launcher's own wallpaper transitions, and
     * toasts. Treating those as app launches would produce phantom interventions and burn trust.
     */
    private fun isInteractiveWindow(event: AccessibilityEvent): Boolean {
        val className = event.className?.toString().orEmpty()
        return className.isNotEmpty() &&
            !className.startsWith("com.android.systemui") &&
            className != "android.widget.Toast"
    }

    private fun labelFor(packageName: String): String = labelCache.getOrPut(packageName) {
        runCatching {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        // Reached when the user switches the service off in Settings; the engine stops receiving
        // instant signals, so the collector's notification fallback becomes the only path.
        EnforcementLog.warn("accessibility unbound — falling back to 15-minute polling")
        labelCache.clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        labelCache.clear()
        super.onDestroy()
    }
}
