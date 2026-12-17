package com.reclaim.core.domain.model

/**
 * Everything that happened inside one enforcement day.
 *
 * Reconstructed from the database on each evaluation rather than cached as counters: the ledger is
 * derived state, so a miscount can never outlive the row that caused it.
 */
data class DayLedger(
    val dayKey: DayKey,
    val buckets: List<UsageBucket>,
    val grants: List<AllowanceGrant>,
    val graceUses: List<GraceUse>,
) {
    val claimedCompletionIds: Set<String> = grants.mapTo(mutableSetOf()) { it.completionId }

    fun bucketsFor(packageName: String): List<UsageBucket> =
        buckets.filter { it.packageName == packageName }

    fun consumedMillis(packageName: String): Long =
        bucketsFor(packageName).sumOf { it.foregroundMillis }

    /** Rounded up: seconds cannot be shaved off an allowance by closing an app at :59. */
    fun consumedMinutes(packageName: String): Int =
        ceilMinutes(consumedMillis(packageName))

    fun grantedMinutesFor(targetKey: String): Int =
        grants.filter { it.targetKey == targetKey }.sumOf { it.minutes }

    fun totalGrantedMinutes(): Int = grants.sumOf { it.minutes }

    fun lastGrantAt(targetKey: String): AllowanceGrant? =
        grants.filter { it.targetKey == targetKey }.maxByOrNull { it.awardedAtElapsedMillis }

    fun graceUsedMinutes(packageName: String): Int =
        graceUses.filter { it.packageName == packageName }.sumOf { it.minutes }

    fun graceUses(packageName: String): Int =
        graceUses.count { it.packageName == packageName }

    /**
     * Wall time at which usage crossed [ownEntitlementMinutes], used to order pool allocation.
     * Null while the app is still inside its own allowance.
     */
    fun exceededOwnEntitlementAt(packageName: String, ownEntitlementMinutes: Int): Long? {
        val budgetMillis = ownEntitlementMinutes * 60_000L
        var running = 0L
        for (bucket in bucketsFor(packageName).sortedBy { it.bucketStartWallMillis }) {
            running += bucket.foregroundMillis
            if (running > budgetMillis) return bucket.bucketEndWallMillis
        }
        return null
    }

    companion object {
        fun ceilMinutes(millis: Long): Int = if (millis <= 0) 0 else ((millis + 59_999) / 60_000).toInt()
    }
}
