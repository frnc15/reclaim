package com.reclaim.core.enforcement

import android.content.Context
import android.provider.Settings
import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.domain.engine.EnforcementCoordinator
import com.reclaim.core.domain.engine.EnforcementVerdict
import com.reclaim.core.domain.engine.InterventionContext
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementEventType
import com.reclaim.core.domain.repository.EnforcementStore
import com.reclaim.core.enforcement.EnforcementLog as Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the overlay and the status screen are allowed to know about the running loop. */
data class EnforcementUiState(
    val running: Boolean = false,
    val foregroundPackage: String? = null,
    val foregroundLabel: String? = null,
    val intervention: InterventionContext? = null,
    val lastEvaluatedAtWallMillis: Long = 0,
)

/**
 * Decides what to do the moment a different app comes to the foreground.
 *
 * It holds no allowance numbers of its own: every decision is a fresh read through
 * [EnforcementCoordinator], so a process death, a worker run, or a second entry point can never leave
 * the loop arguing with the ledger. The only thing remembered is which intervention was already shown,
 * because a wall that re-animates on every accessibility event is worse than no wall at all.
 */
@Singleton
class EnforcementEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val coordinator: EnforcementCoordinator,
    private val store: EnforcementStore,
    private val clock: ReclaimClock,
    private val notifier: InterventionNotifier,
    @EnforcementScope private val scope: CoroutineScope,
) {

    private val _state = MutableStateFlow(EnforcementUiState())
    val state: StateFlow<EnforcementUiState> = _state.asStateFlow()

    private var lastForeground: String? = null
    private var shownFor: String? = null

    val isRunning: Boolean get() = _state.value.running

    fun start() {
        if (_state.value.running) return
        Log.detail("monitoring started")
        _state.update { it.copy(running = true) }
        log(EnforcementEventType.MONITORING_STARTED, null)
    }

    fun stop() {
        if (!_state.value.running) return
        Log.detail("monitoring stopped")
        _state.update { it.copy(running = false, intervention = null) }
        shownFor = null
        lastForeground = null
        notifier.cancel()
        log(EnforcementEventType.MONITORING_STOPPED, null)
    }

    /**
     * Accessibility entry point.
     *
     * Returns immediately: the window-changed callback runs on the service's main thread and blocking
     * it is how accessibility services get disabled by the system for being unresponsive.
     */
    fun onForegroundPackage(packageName: String?, label: String?) {
        if (!_state.value.running || packageName == null) return
        if (packageName == context.packageName) {
            // Drawing the wall itself reports a window change under our own package. Only a resumed
            // activity means the user is really looking at Reclaim; otherwise the wall would hide itself.
            if (!EnforcementRuntime.reclaimUiVisible) return
            // Inside Reclaim the user is already doing something about it; never wall our own screen.
            lastForeground = packageName
            _state.update {
                it.copy(foregroundPackage = packageName, foregroundLabel = label, intervention = null)
            }
            return
        }
        if (packageName == lastForeground) return
        lastForeground = packageName
        scope.launch { evaluate(packageName, label) }
    }

    /** Call after anything that changes the numbers: a grant, a grace use, an edited policy. */
    fun refresh() {
        val pkg = lastForeground ?: return
        shownFor = null
        scope.launch { evaluate(pkg, _state.value.foregroundLabel) }
    }

    /** Clears the wall without changing the ledger, used when the user leaves via the overlay. */
    fun dismissIntervention() {
        _state.update { it.copy(intervention = null) }
        shownFor = null
    }

    private suspend fun evaluate(packageName: String, label: String?) {
        val snapshot = runCatching { coordinator.snapshot() }.getOrNull() ?: return
        val verdict = coordinator.verdictFor(packageName, snapshot)
        // Without the overlay permission a block cannot be drawn, so it degrades to the same alert the
        // notify-only mode sends instead of silently doing nothing.
        val intervention = when {
            verdict is EnforcementVerdict.Intervene && Settings.canDrawOverlays(context) -> verdict.context
            verdict is EnforcementVerdict.Intervene -> {
                Log.decision("$packageName blocked but overlay permission is off — notified instead")
                notifier.nudge(verdict.context)
                null
            }

            else -> null
        }

        if (intervention == null) {
            shownFor = null
            if (verdict is EnforcementVerdict.Nudge) notifier.nudge(verdict.context)
        } else {
            val signature = "$packageName:${intervention.reason}:${intervention.overrunMinutes}"
            if (signature != shownFor) {
                shownFor = signature
                Log.decision("wall: $packageName ${intervention.reason} overrun=${intervention.overrunMinutes}min")
                log(
                    EnforcementEventType.INTERVENTION_SHOWN,
                    packageName,
                    "${intervention.reason} overrun=${intervention.overrunMinutes}min"
                )
            }
        }

        _state.update {
            it.copy(
                foregroundPackage = packageName,
                foregroundLabel = label ?: intervention?.label ?: packageName,
                intervention = intervention,
                lastEvaluatedAtWallMillis = snapshot.reading.wallMillis,
            )
        }
    }

    private fun log(type: EnforcementEventType, packageName: String?, detail: String? = null) {
        val reading = clock.now()
        scope.launch {
            store.logEvent(
                EnforcementEvent(
                    type = type,
                    at = reading,
                    dayKey = DayKey.of(reading, store.settings().dayStartHour),
                    packageName = packageName,
                    detail = detail,
                )
            )
        }
    }
}
