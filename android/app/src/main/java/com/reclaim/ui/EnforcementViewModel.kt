package com.reclaim.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reclaim.core.data.inventory.AppInventory
import com.reclaim.core.data.repository.AppRow
import com.reclaim.core.data.repository.CatalogRepository
import com.reclaim.core.data.repository.CatalogSnapshot
import com.reclaim.core.domain.model.AppCategory
import com.reclaim.core.domain.model.AttemptOutcome
import com.reclaim.core.domain.model.DayStatus
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.InterventionMode
import com.reclaim.core.domain.engine.EnforcementCoordinator
import com.reclaim.core.domain.repository.ChallengeRepository
import com.reclaim.core.domain.repository.EnforcementStore
import com.reclaim.core.enforcement.EnforcementStatusProbe
import com.reclaim.core.enforcement.service.EnforcementService
import com.reclaim.core.enforcement.usage.UsageCollectionWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Everything the enforcement status screen shows, in one immutable value.
 *
 * The numbers are re-read from the ledger rather than accumulated here: a screen that keeps its own
 * running total can drift from the database, and in this product a drifted total is either a false
 * block or a free afternoon.
 */
data class EnforcementUiState(
    val initialised: Boolean = false,
    val dayKey: DayKey? = null,
    val settings: EnforcementSettings = EnforcementSettings(),
    val status: DayStatus? = null,
    val dayTotalConsumedMinutes: Int = 0,
    val dayTotalEarnedMinutes: Int = 0,
    val poolGrantedMinutes: Int = 0,
    val poolRemainingMinutes: Int = 0,
    val blockedApps: List<AppRow> = emptyList(),
    val clockSuspect: Boolean = false,
    val health: EnforcementHealthView = EnforcementHealthView(),
    val catalog: CatalogSnapshot = CatalogSnapshot(emptyList(), 0, 0),
    val recentEvents: List<EnforcementEvent> = emptyList(),
    val challengesOpenedToday: Int = 0,
    val challengesPassedToday: Int = 0,
    val challengeMinutesToday: Int = 0,
    val notice: String? = null,
) {
    val managedRows: List<AppRow> get() = catalog.rows.filter { it.policy.isManaged }
    val unmanagedRows: List<AppRow> get() = catalog.rows.filter { !it.policy.isManaged && !it.policy.isEssential }

    /** "Used today" list: anything with minutes, biggest first, without repeating the managed section. */
    fun usedTodayRows(): List<AppRow> =
        catalog.rows.filter { it.usedMinutes > 0 && !it.policy.isManaged }
            .sortedByDescending { it.usedMinutes }
            .take(USED_TODAY_ROWS)

    /** The ledger's own per-app verdict, so the card and the wall can never disagree on a number. */
    fun statusFor(packageName: String): AppAllowanceView? = status?.statusFor(packageName)?.let {
        AppAllowanceView(
            entitlementMinutes = it.entitlementMinutes,
            consumedMinutes = it.consumedMinutes,
            remainingMinutes = it.remainingMinutes,
            sharedMinutesAvailable = it.sharedMinutesAvailable,
            overrunMinutes = it.overrunMinutes,
            blocked = it.isBlocked,
        )
    }

    companion object {
        private const val USED_TODAY_ROWS = 12
    }
}

/** Flattened [com.reclaim.core.enforcement.EnforcementHealth] so the UI layer does not import probes. */
data class EnforcementHealthView(
    val usageAccess: Boolean = false,
    val overlay: Boolean = false,
    val accessibility: Boolean = false,
    val ignoringBatteryOptimizations: Boolean = false,
    val serviceRunning: Boolean = false,
    val notifications: Boolean = false,
    val collectionScheduled: Boolean = false,
    val lastCollectedAtWallMillis: Long? = null,
) {
    val canTrack: Boolean get() = usageAccess
    val canBlock: Boolean get() = usageAccess && overlay && accessibility
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class EnforcementViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val coordinator: EnforcementCoordinator,
    private val store: EnforcementStore,
    private val catalogRepo: CatalogRepository,
    private val inventory: AppInventory,
    private val probe: EnforcementStatusProbe,
    private val challengeHistory: ChallengeRepository,
) : ViewModel() {

    private val dayKey = MutableStateFlow<DayKey?>(null)
    private val _state = MutableStateFlow(EnforcementUiState())
    val state: StateFlow<EnforcementUiState> = _state.asStateFlow()

    init {
        combine(
            dayKey.filterNotNull().flatMapLatest { key -> catalogRepo.observeCatalog(key) },
            store.recentEvents(RECENT_EVENTS),
        ) { catalog, events -> catalog to events }
            .onEach { (catalog, events) ->
                _state.update { it.copy(catalog = catalog, recentEvents = events) }
            }
            .launchIn(viewModelScope)

        refresh()
    }

    /** Pulls the ledger, the clock and the permission state. Called on resume and on a timer. */
    fun refresh() {
        viewModelScope.launch {
            val snap = runCatching { coordinator.snapshot() }.getOrNull()
            if (snap == null) {
                _state.update { it.copy(notice = "Enforcement state could not be read. Retry from this screen.") }
                return@launch
            }
            dayKey.value = snap.dayKey
            // WorkManager's resolve-unique-work future blocks, and the probe reaches into Settings.Secure —
            // neither belongs on the main thread, which this scope dispatches on by default.
            val (health, collectionScheduled) = withContext(Dispatchers.IO) {
                probe.snapshot(catalogRepo.lastCollectedAt()) to UsageCollectionWorker.isScheduled(context)
            }
            // Read from the attempt rows rather than kept as a running total here: the same reason the
            // minutes are, which is that a screen with its own arithmetic is a screen that can be wrong.
            val history = runCatching { challengeHistory.attemptsOnDay(snap.dayKey) }.getOrDefault(emptyList())
            val passed = history.filter { it.outcome == AttemptOutcome.PASSED }
            _state.update {
                it.copy(
                    initialised = true,
                    dayKey = snap.dayKey,
                    settings = snap.settings,
                    status = snap.status,
                    dayTotalConsumedMinutes = snap.status.totalConsumedMinutes,
                    dayTotalEarnedMinutes = snap.status.totalEarnedMinutes,
                    poolGrantedMinutes = snap.status.poolMinutesGranted,
                    poolRemainingMinutes = snap.status.poolMinutesRemaining,
                    blockedApps = snap.status.blockedPackages.mapNotNull { pkg ->
                        it.catalog.rows.firstOrNull { row -> row.packageName == pkg }
                    },
                    clockSuspect = snap.clockSuspect,
                    challengesOpenedToday = history.size,
                    challengesPassedToday = passed.size,
                    challengeMinutesToday = passed.sumOf { it.grantedMinutes },
                    health = EnforcementHealthView(
                        usageAccess = health.usageAccess,
                        overlay = health.overlay,
                        accessibility = health.accessibility,
                        ignoringBatteryOptimizations = health.ignoringBatteryOptimizations,
                        serviceRunning = health.serviceRunning,
                        notifications = health.notifications,
                        collectionScheduled = collectionScheduled,
                        lastCollectedAtWallMillis = health.lastCollectedAtWallMillis,
                    ),
                )
            }
        }
    }

    /** Keeps the permission panel honest while the screen is open, without a wake-locking timer. */
    fun startPolling() {
        viewModelScope.launch {
            while (true) {
                delay(REFRESH_MILLIS)
                refresh()
            }
        }
    }

    fun updateSettings(transform: (EnforcementSettings) -> EnforcementSettings) {
        viewModelScope.launch {
            val next = runCatching { transform(store.settings()) }.getOrNull() ?: return@launch
            store.saveSettings(next)
            _state.update { it.copy(settings = next) }
            applyRuntime(next)
        }
    }

    fun setInterventionMode(mode: InterventionMode) = updateSettings { it.copy(intervention = mode) }

    fun setDayStartHour(hour: Int) = updateSettings { it.copy(dayStartHour = hour.coerceIn(0, 23)) }

    fun setDailyEarnCap(minutes: Int) = updateSettings { it.copy(maxEarnedMinutesPerDay = minutes.coerceAtLeast(0)) }

    fun setEntertainmentCap(minutes: Int?) =
        updateSettings { it.copy(entertainmentCapMinutesPerDay = minutes?.coerceAtLeast(0)) }

    fun setMinimumGrant(minutes: Int) = updateSettings { it.copy(minGrantMinutes = minutes.coerceAtLeast(1)) }

    fun setLowWarning(minutes: Int) = updateSettings { it.copy(lowWarningMinutes = minutes.coerceAtLeast(0)) }

    fun setManaged(row: AppRow, isManaged: Boolean) {
        viewModelScope.launch {
            // Turning management on for a fresh app adopts the category defaults; the user can then
            // narrow them. A zero allowance would otherwise block the app the instant it is enabled.
            if (isManaged && row.policy.baseMinutes <= 0) {
                catalogRepo.setAllowance(row.packageName, 30, row.policy.maxEarnedMinutes, row.policy.graceMinutes, row.policy.graceUsesPerDay, row.policy.cooldownMinutes)
            }
            catalogRepo.setManaged(row.packageName, isManaged)
            if (isManaged && probe.hasUsageAccess()) UsageCollectionWorker.schedule(context)
            _state.update { it.copy(notice = "${row.label}: ${if (isManaged) "now managed" else "no longer restricted"}") }
        }
    }

    fun setEssential(row: AppRow, isEssential: Boolean) {
        viewModelScope.launch {
            catalogRepo.setEssential(row.packageName, isEssential)
            if (isEssential) catalogRepo.setManaged(row.packageName, false)
            _state.update { it.copy(notice = "${row.label}: ${if (isEssential) "always allowed" else "no longer exempt"}") }
        }
    }

    fun setCategory(row: AppRow, category: AppCategory) {
        viewModelScope.launch { catalogRepo.setCategory(row.packageName, category) }
    }

    fun setAllowance(row: AppRow, base: Int, maxEarned: Int, grace: Int, graceUses: Int, cooldown: Int) {
        viewModelScope.launch {
            catalogRepo.setAllowance(row.packageName, base, maxEarned, grace, graceUses, cooldown)
            _state.update { it.copy(notice = "${row.label}: allowance saved") }
        }
    }

    /** Rebuilds the installed-app list, then re-reads today. Needed the first time usage access lands. */
    fun refreshInventory() {
        viewModelScope.launch {
            _state.update { it.copy(notice = "Scanning installed apps…") }
            val count = runCatching { inventory.refresh() }.getOrDefault(0)
            if (probe.hasUsageAccess()) {
                UsageCollectionWorker.schedule(context)
                UsageCollectionWorker.runNow(context)
            }
            _state.update { it.copy(notice = "$count apps available to manage") }
            delay(INVENTORY_SETTLE_MILLIS)
            refresh()
        }
    }

    fun usageAccessIntent() = probe.usageAccessSettings()

    fun overlayIntent() = probe.overlaySettings()

    fun accessibilityIntent() = probe.accessibilitySettings()

    fun batteryIntent() = probe.batterySettings()

    /**
     * Null when already granted, or when the OS predates the runtime permission.
     *
     * The literal rather than `Manifest.permission.POST_NOTIFICATIONS`, whose field is API 33: the app
     * still has to compile and run unchanged on API 29.
     */
    val notificationPermission: String?
        get() = if (probe.notificationsGranted()) null else POST_NOTIFICATIONS

    fun collectNow() {
        viewModelScope.launch {
            if (!probe.hasUsageAccess()) {
                _state.update { it.copy(notice = "Usage access is required before screen time can be read.") }
                return@launch
            }
            UsageCollectionWorker.runNow(context)
            _state.update { it.copy(notice = "Collecting usage…") }
            delay(INVENTORY_SETTLE_MILLIS)
            refresh()
        }
    }

    /** Starts or stops the overlay loop to match the chosen mode and what is actually granted. */
    fun restartService() {
        viewModelScope.launch {
            applyRuntime(store.settings())
            refresh()
        }
    }

    fun consumeNotice() = _state.update { it.copy(notice = null) }

    private suspend fun applyRuntime(settings: EnforcementSettings) {
        if (probe.hasUsageAccess()) {
            UsageCollectionWorker.schedule(context)
        } else {
            UsageCollectionWorker.cancel(context)
            EnforcementService.stop(context)
            return
        }
        val wantsWall = settings.intervention != InterventionMode.OFF && probe.isAccessibilityEnabled()
        if (wantsWall) EnforcementService.start(context) else EnforcementService.stop(context)
    }

    companion object {
        private const val RECENT_EVENTS = 12
        private const val REFRESH_MILLIS = 15_000L
        private const val INVENTORY_SETTLE_MILLIS = 1_500L
        private const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    }
}
