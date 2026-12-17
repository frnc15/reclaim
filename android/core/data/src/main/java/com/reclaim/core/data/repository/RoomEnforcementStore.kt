package com.reclaim.core.data.repository

import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.data.local.AppPolicyDao
import com.reclaim.core.data.local.ClockDao
import com.reclaim.core.data.local.EnforcementEventEntity
import com.reclaim.core.data.local.EventDao
import com.reclaim.core.data.local.GraceDao
import com.reclaim.core.data.local.GrantDao
import com.reclaim.core.data.local.ReclaimDatabase
import com.reclaim.core.data.local.SettingsDao
import com.reclaim.core.data.local.UsageDao
import com.reclaim.core.data.local.toDomain
import com.reclaim.core.data.local.toDomainEvents
import com.reclaim.core.data.local.toEntity
import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.DayLedger
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.GraceUse
import com.reclaim.core.domain.model.UsageBucket
import com.reclaim.core.domain.engine.ClockState
import com.reclaim.core.domain.repository.EnforcementStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Room-backed ledger storage.
 *
 * There is no caching layer here on purpose. [DayLedger] is derived state that the UI observes
 * through the database's invalidation tracker, so a screen can never disagree with the enforcement
 * service about how many minutes are left — the cost is a few indexed sums per evaluation, which on
 * a day's worth of rows is well under a millisecond.
 */
@Singleton
class RoomEnforcementStore @Inject constructor(
    database: ReclaimDatabase,
    private val clock: ReclaimClock,
) : EnforcementStore {

    private val apps: AppPolicyDao = database.appPolicyDao()
    private val usage: UsageDao = database.usageDao()
    private val grants: GrantDao = database.grantDao()
    private val grace: GraceDao = database.graceDao()
    private val time: ClockDao = database.clockDao()
    private val settings: SettingsDao = database.settingsDao()
    private val events: EventDao = database.eventDao()

    override suspend fun settings(): EnforcementSettings =
        settings.get()?.toDomain(settings.activeLockouts()) ?: EnforcementSettings()

    override suspend fun saveSettings(newSettings: EnforcementSettings) {
        settings.save(newSettings.toEntity())
        settings.clearLockouts()
        newSettings.lockouts.forEach { settings.insertLockout(it.toEntity()) }
    }

    override suspend fun policies(): List<AppPolicy> = apps.enforced().map { it.toDomain() }

    override suspend fun policy(packageName: String): AppPolicy? = apps.byPackage(packageName)?.toDomain()

    override suspend fun savePolicy(policy: AppPolicy) {
        apps.upsert(policy.toEntity(lastSeenAtWallMillis = clock.now().wallMillis, isInstalled = true))
    }

    override suspend fun clockState(): ClockState? = time.get()?.toDomain()

    override suspend fun saveClockState(state: ClockState) = time.save(state.toEntity())

    override suspend fun dayLedger(dayKey: DayKey): DayLedger {
        val key = dayKey.iso
        return DayLedger(
            dayKey = dayKey,
            buckets = usage.forDay(key).map { it.toDomain() },
            grants = grants.forDay(key).map { it.toDomain() },
            graceUses = grace.forDay(key).map { it.toDomain() },
        )
    }

    override suspend fun recordBuckets(buckets: List<UsageBucket>) {
        if (buckets.isEmpty()) return
        val now = clock.now()
        usage.upsertAll(buckets.map { it.toEntity(now) })
    }

    override suspend fun recordGrant(grant: AllowanceGrant): Boolean =
        grants.insert(grant.toEntity()) != ALREADY_CLAIMED

    override suspend fun recordGraceUse(use: GraceUse) {
        grace.insert(use.toEntity())
    }

    override suspend fun logEvent(event: EnforcementEvent) {
        events.insert(event.toEntity())
    }

    override fun recentEvents(limit: Int): Flow<List<EnforcementEvent>> =
        events.observeRecent(limit).map { rows: List<EnforcementEventEntity> -> rows.toDomainEvents() }

    override suspend fun pruneHistory(oldestDayKey: DayKey) {
        val key = oldestDayKey.iso
        usage.deleteOlderThan(key)
        grants.deleteOlderThan(key)
        grace.deleteOlderThan(key)
        events.deleteOlderThan(key)
    }

    private companion object {
        const val ALREADY_CLAIMED = -1L
    }
}
