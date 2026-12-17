package com.reclaim.core.enforcement.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.reclaim.core.domain.model.InterventionMode
import com.reclaim.core.enforcement.di.EnforcementEntryPoint
import com.reclaim.core.enforcement.service.EnforcementService
import com.reclaim.core.enforcement.usage.UsageCollectionWorker
import dagger.hilt.EntryPoints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope

/**
 * Puts enforcement back together after a reboot or an update.
 *
 * Both are the moments a self-controlled user is most likely to lose protection: the phone restarts
 * overnight, the system kills the service for memory, or the Play update replaces the process. Nothing
 * here decides policy — it re-schedules the collector and asks the ledger whether the user wanted
 * blocking on at all, so a reboot cannot quietly turn restrictions off or back on.
 */
class EnforcementRestartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED) return
        val deps = runCatching { EntryPoints.get(context.applicationContext, EnforcementEntryPoint::class.java) }
            .getOrNull() ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            runCatching {
                val settings = deps.store().settings()
                val policies = deps.store().policies()
                // Nothing configured yet means onboarding has not finished; scheduling a collector for an
                // empty rule set would only wake the phone.
                if (policies.isEmpty()) return@runCatching

                UsageCollectionWorker.schedule(context)
                if (settings.intervention != InterventionMode.OFF && Settings.canDrawOverlays(context)) {
                    EnforcementService.start(context)
                }
            }
            pending.finish()
        }
    }

    private companion object {
        // String literals, because QUICKBOOT_POWERON has never been a public Intent constant and
        // manufacturer variants are matched by name.
        val HANDLED = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
        )
    }
}
