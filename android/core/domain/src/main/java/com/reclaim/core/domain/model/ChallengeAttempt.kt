package com.reclaim.core.domain.model

enum class AttemptOutcome {
    PASSED,
    FAILED,

    /** Left mid-challenge. Recorded so a pattern of abandoned work is visible in the reports. */
    ABANDONED,
}

/**
 * One go at one challenge.
 *
 * [detail] is a description of the answer, not the answer: word counts and durations rather than the text
 * someone wrote about their evening. The product promises the phone holds the least it can, and a journal
 * of everything typed into Reclaim is not the least it can.
 */
data class ChallengeAttempt(
    val attemptId: String,
    val challengeId: String,
    val dayKey: DayKey,
    val category: ChallengeCategory,
    val difficulty: ChallengeDifficulty,
    val outcome: AttemptOutcome,
    val targetKey: String,
    val requestedMinutes: Int,
    /** Zero for a failed or refused attempt; the ledger's trimmed figure for a paid one. */
    val grantedMinutes: Int,
    val startedAtWallMillis: Long,
    val startedAtElapsedMillis: Long,
    val finishedAtWallMillis: Long,
    val finishedAtElapsedMillis: Long,
    val detail: String,
) {
    val durationSeconds: Long
        get() = ((finishedAtElapsedMillis - startedAtElapsedMillis) / 1000).coerceAtLeast(0)
}
