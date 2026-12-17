package com.reclaim.core.domain.model

/**
 * One collector write for one package over one bucket.
 *
 * The bucket window is part of the identity, so a retried WorkManager run upserts the same row
 * instead of double-counting usage. Everything downstream sums these.
 */
data class UsageBucket(
    val packageName: String,
    val dayKey: DayKey,
    val bucketStartWallMillis: Long,
    val bucketEndWallMillis: Long,
    val foregroundMillis: Long,
    val launchCount: Int,
) {
    val identity: String get() = "$packageName@$bucketStartWallMillis"
}
