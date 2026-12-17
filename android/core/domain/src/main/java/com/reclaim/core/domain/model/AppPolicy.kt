package com.reclaim.core.domain.model

/** Per-application rules. Every minute budget is in whole minutes; enforcement is minute-grained. */
data class AppPolicy(
    val packageName: String,
    val label: String,
    val category: AppCategory,
    val isManaged: Boolean = category.suggestedManaged,
    /** Calls, maps, messages, wallet: never blocked, no matter what the numbers say. */
    val isEssential: Boolean = false,
    /** Daily base allowance from the allowance pool, not including anything earned. */
    val baseMinutes: Int = 30,
    /** Ceiling on minutes earned through challenges for this app today. */
    val maxEarnedMinutes: Int = 45,
    /** One "just this once" extension, recorded explicitly so it cannot silently repeat. */
    val graceMinutes: Int = 3,
    val graceUsesPerDay: Int = 2,
    /** Minimum spacing between grants targeting this app, to stop minute-farming. */
    val cooldownMinutes: Int = 10,
)
