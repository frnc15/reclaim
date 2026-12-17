package com.reclaim.core.domain.model

enum class ChallengeCategory {
    PROGRAMMING,
    KNOWLEDGE,
    PRODUCTIVITY,
    PHYSICAL_OFFLINE,
    CREATIVE,
}

/**
 * A challenge the user finished and is now redeeming minutes for.
 *
 * The caller only constructs this after evaluation has passed, so the ledger does not second-guess
 * how the challenge was graded — it only guards how minutes are awarded.
 */
data class ChallengeCompletion(
    val completionId: String,
    val challengeId: String,
    val category: ChallengeCategory,
    val rewardMinutes: Int,
    val target: GrantTarget,
    val completedAtWallMillis: Long,
    val completedAtElapsedMillis: Long,
)
