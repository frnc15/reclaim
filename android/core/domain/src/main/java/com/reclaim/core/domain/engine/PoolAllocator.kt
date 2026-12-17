package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.AppPolicy
import kotlin.math.max

/**
 * An app that has run past its own base + directly-earned + grace minutes, and therefore has to
 * draw on the shared pool.
 */
data class AppExcess(
    val packageName: String,
    val excessMinutes: Int,
    /** When it crossed its own budget — earliest first, so the app you hit first gets served first. */
    val exceededAtWallMillis: Long,
)

/**
 * Hands out shared entertainment minutes to whichever apps actually need them.
 *
 * Deterministic on purpose: the same ledger must produce the same allocation every time it is
 * replayed, or the dashboard would disagree with the blocker.
 */
object PoolAllocator {

    fun allocate(
        poolMinutes: Int,
        excesses: List<AppExcess>,
    ): Map<String, Int> {
        if (poolMinutes <= 0) return emptyMap()
        var remaining = poolMinutes
        val allocation = LinkedHashMap<String, Int>()
        for (excess in excesses.sortedWith(compareBy({ it.exceededAtWallMillis }, { it.packageName }))) {
            if (remaining <= 0) break
            val grant = max(0, minOf(excess.excessMinutes, remaining))
            if (grant > 0) {
                allocation[excess.packageName] = grant
                remaining -= grant
            }
        }
        return allocation
    }

    fun excessFor(
        policy: AppPolicy,
        consumedMinutes: Int,
        ownEntitlementMinutes: Int,
        exceededAtWallMillis: Long?,
    ): AppExcess? {
        val excess = consumedMinutes - ownEntitlementMinutes
        if (excess <= 0 || exceededAtWallMillis == null) return null
        return AppExcess(policy.packageName, excess, exceededAtWallMillis)
    }
}
