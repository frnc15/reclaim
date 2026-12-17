package com.reclaim.core.domain.repository

import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.DayLedger
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.GraceUse
import com.reclaim.core.domain.model.UsageBucket
import com.reclaim.core.domain.engine.ClockState
import kotlinx.coroutines.flow.Flow

/**
 * Everything the enforcement loop needs to remember, behind one port.
 *
 * Deliberately small and deliberately local: the app never asks a server whether an allowance is
 * spent, so this is the only storage the decision path depends on. Implementations must be safe to
 * call from a worker, a service and the UI at the same time.
 */
interface EnforcementStore {

    suspend fun settings(): EnforcementSettings

    suspend fun saveSettings(settings: EnforcementSettings)

    /**
     * The apps the ledger evaluates: managed or essential, and still installed. Anything else has no
     * status to compute — absence *is* how "not selected for management" is represented, which keeps
     * the ledger proportional to the number of rules rather than to the number of apps.
     */
    suspend fun policies(): List<AppPolicy>

    suspend fun policy(packageName: String): AppPolicy?

    suspend fun savePolicy(policy: AppPolicy)

    suspend fun clockState(): ClockState?

    suspend fun saveClockState(state: ClockState)

    suspend fun dayLedger(dayKey: DayKey): DayLedger

    suspend fun recordBuckets(buckets: List<UsageBucket>)

    /** False when the completion had already been claimed, in which case nothing was written. */
    suspend fun recordGrant(grant: AllowanceGrant): Boolean

    suspend fun recordGraceUse(use: GraceUse)

    suspend fun logEvent(event: EnforcementEvent)

    fun recentEvents(limit: Int): Flow<List<EnforcementEvent>>

    /**
     * Drops everything belonging to days before [oldestDayKey]. Retention is a privacy feature, not
     * housekeeping: the product promises usage detail does not pile up forever on the phone.
     */
    suspend fun pruneHistory(oldestDayKey: DayKey)
}
