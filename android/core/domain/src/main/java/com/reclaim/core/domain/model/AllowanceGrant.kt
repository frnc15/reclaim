package com.reclaim.core.domain.model

/** What a reward is attached to. */
sealed interface GrantTarget {
    /** Stable string used for lookups and persistence. */
    val key: String

    data class App(val packageName: String) : GrantTarget {
        override val key: String = "app:$packageName"
    }

    /** Shared minutes any managed application may draw from, allocated as they are spent. */
    data object EntertainmentPool : GrantTarget {
        override val key: String = POOL_KEY
    }

    companion object {
        const val POOL_KEY = "pool"

        fun fromKey(key: String): GrantTarget =
            if (key == POOL_KEY) EntertainmentPool else App(key.removePrefix("app:"))
    }
}

/**
 * Screen time bought with a completed challenge.
 *
 * Grants live inside one [DayKey] and expire with it: minutes cannot be stockpiled on a Sunday to
 * spend at 4 AM on Tuesday.
 */
data class AllowanceGrant(
    val id: String,
    val dayKey: DayKey,
    val targetKey: String,
    val minutes: Int,
    /** The challenge completion that produced this grant. Unique — claiming twice is impossible. */
    val completionId: String,
    val challengeCategory: ChallengeCategory,
    val awardedAtWallMillis: Long,
    val awardedAtElapsedMillis: Long,
) {
    val target: GrantTarget get() = GrantTarget.fromKey(targetKey)
}
