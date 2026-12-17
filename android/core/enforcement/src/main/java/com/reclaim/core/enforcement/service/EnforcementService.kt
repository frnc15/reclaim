package com.reclaim.core.enforcement.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.provider.Settings
import android.view.WindowManager
import com.reclaim.core.domain.engine.EnforcementCoordinator
import com.reclaim.core.domain.engine.GraceResult
import com.reclaim.core.enforcement.EnforcementEngine
import com.reclaim.core.enforcement.EnforcementLog
import com.reclaim.core.enforcement.EnforcementRuntime
import com.reclaim.core.enforcement.EnforcementUiState
import com.reclaim.core.enforcement.InterventionNotifier
import com.reclaim.core.enforcement.overlay.InterventionOverlay
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Owns the overlay window the intervention wall is drawn into.
 *
 * A service rather than an activity because the wall has to appear while another app is on screen —
 * that is the entire point — and only a service outlives the foreground app. The notification is not
 * decoration: on Android 14+ a `specialUse` service is killed without it, and the ongoing notification
 * is also the honest signal to the user that monitoring is live.
 */
@AndroidEntryPoint
class EnforcementService : Service() {

    @Inject lateinit var engine: EnforcementEngine
    @Inject lateinit var notifier: InterventionNotifier
    @Inject lateinit var coordinator: EnforcementCoordinator

    private var overlay: InterventionOverlay? = null
    private var collectJob: Job? = null
    private var lastStatusText: String? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        EnforcementRuntime.serviceIsRunning = true
        notifier.ensureChannels()
        startAsForeground("Waiting for an app to run out of time")
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        overlay = InterventionOverlay(
            context = this,
            windowManager = windowManager,
            onEarn = { openReclaim() },
            onGrace = { takeGrace() },
        )
        EnforcementLog.detail("service created (overlay=${Settings.canDrawOverlays(this)})")
        engine.start()
        observeEngine()
        // Anything that happened while the process was dead — usage in the system log, an elapsed
        // night — is folded into the ledger before the next decision is made.
        serviceScope.launch { runCatching { coordinator.snapshot() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        engine.start()
        observeEngine()
        return START_STICKY
    }

    override fun onDestroy() {
        EnforcementRuntime.serviceIsRunning = false
        collectJob?.cancel()
        uiScope.cancel()
        overlay?.hide()
        overlay = null
        engine.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeEngine() {
        if (collectJob?.isActive == true) return
        collectJob = uiScope.launch {
            engine.state.collect { state ->
                // An uncaught throw would end this collection for the rest of the service's life, and a
                // loop that no longer renders keeps deciding correctly while the screen shows nothing.
                runCatching { render(state) }
                    .onFailure { EnforcementLog.warn("overlay update failed", it) }
            }
        }
    }

    private fun render(state: EnforcementUiState) {
        val intervention = state.intervention
        if (intervention != null && Settings.canDrawOverlays(this)) {
            // The permission can be revoked between the check and the add, which throws
            // BadTokenException; a crashing service would take the ledger with it.
            runCatching { overlay?.show(intervention) }
                .onFailure { EnforcementLog.warn("overlay refused, falling back to notification", it) }
            EnforcementLog.detail("wall drawn for ${intervention.packageName} (${overlay?.isShowing == true})")
            startAsForeground("${intervention.label}: allowance spent")
        } else {
            if (intervention != null) {
                EnforcementLog.detail("wall suppressed for ${intervention.packageName}: overlay permission off")
            }
            overlay?.hide()
            val watching = state.foregroundLabel ?: state.foregroundPackage
            startAsForeground(watching?.let { "Watching $it" } ?: "Reclaim is watching screen time")
        }
    }

    private fun takeGrace() {
        val packageName = engine.state.value.foregroundPackage ?: return
        serviceScope.launch {
            val result = coordinator.takeGrace(packageName)
            // The snapshot is huge and full of every app's minutes; one line per decision is enough.
            val summary = when (result) {
                is GraceResult.Granted -> {
                    val status = result.snapshot.status.apps[packageName]
                    "granted ${result.use.minutes}min" +
                        (status?.let { ", consumed=${it.consumedMinutes}min, grace left=${it.graceUsesRemaining}" } ?: "")
                }

                is GraceResult.Refused -> "refused: ${result.reason}"
            }
            EnforcementLog.decision("grace $packageName -> $summary")
            engine.refresh()
        }
    }

    private fun openReclaim() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) {
            EnforcementLog.warn("no launch intent for our own package")
            return
        }
        launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        // The wall knows which app ran out; the earn screen needs the same answer or it would offer minutes
        // for the wrong target. The bare package name is the route segment — GrantTarget.fromKey reads it
        // back as an App target, and the pool arrives as its own key.
        engine.state.value.foregroundPackage
            ?.takeIf { it != packageName }
            ?.let { blocked -> launch.putExtra(EXTRA_EARN_TARGET, blocked) }
        startActivity(launch)
    }

    private fun startAsForeground(text: String) {
        if (text == lastStatusText) return
        lastStatusText = text
        val notification = notifier.serviceNotification(text)
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            // Failing here means Android is killing the loop; the status screen will show it as stopped.
            EnforcementLog.warn("startForeground refused: ${it.message}")
        }
    }

    /**
     * Entry point used by the accessibility service, the boot receiver and the UI.
     *
     * Returns false when the prerequisites for a wall are missing, so callers can route the user to the
     * permission screen instead of quietly running a service that cannot enforce anything.
     */
    companion object {
        private const val NOTIFICATION_ID = 42

        /**
         * Carried on the launch intent from the wall and from an alert notification: the package whose
         * minutes ran out, so Reclaim opens straight onto offers that will actually unlock it.
         */
        const val EXTRA_EARN_TARGET = "com.reclaim.extra.EARN_TARGET"

        fun canEnforce(context: Context): Boolean = Settings.canDrawOverlays(context)

        fun start(context: Context) {
            val intent = Intent(context, EnforcementService::class.java)
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            }
        }

        /**
         * Stopped by name rather than with an action: `startService(stopIntent)` on a dead service
         * creates it, which logs a monitoring start nobody asked for and draws the notification back.
         */
        fun stop(context: Context) {
            if (!EnforcementRuntime.serviceIsRunning) return
            context.stopService(Intent(context, EnforcementService::class.java))
        }
    }
}
