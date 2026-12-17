package com.reclaim.core.domain.model

enum class ChallengeDifficulty {
    BEGINNER,
    INTERMEDIATE,
    ADVANCED,
}

/**
 * What the user actually has to do, and therefore how it can be graded.
 *
 * Three shapes cover the whole product: something with a right answer, something that needs to be
 * written, and something that takes time. Keeping them as a sealed interface means the runner cannot
 * forget a case, and a future AI-graded essay is a fourth case rather than a rewrite.
 */
sealed interface ChallengeContent {
    /** Auto-graded on device. [code] carries the snippet for comprehension questions. */
    data class MultipleChoice(
        val prompt: String,
        val code: String?,
        val options: List<String>,
        val correctIndex: Int,
        val explanation: String,
    ) : ChallengeContent {
        val isValid: Boolean get() = options.size >= 2 && correctIndex in options.indices
    }

    /** Graded on length plus the criteria the user confirms they met — see [com.reclaim.core.domain.engine.ChallengeEvaluator]. */
    data class WrittenTask(
        val prompt: String,
        val minWords: Int,
        val criteria: List<String>,
    ) : ChallengeContent

    /** Nothing to grade except elapsed time, which is why the time is measured monotonically. */
    data class TimedTask(
        val minutes: Int,
        val prompt: String,
        val attestation: String,
    ) : ChallengeContent
}

/**
 * One offer in the challenge bank.
 *
 * Authored offline and shipped with the app so the reward path never depends on a server: the wall has
 * to be able to pay out on a plane. [rewardMinutes] is a request, not a promise — the ledger trims it to
 * whatever headroom the caps leave and refuses it if the remainder falls below the minimum grant.
 */
data class Challenge(
    val id: String,
    val category: ChallengeCategory,
    val difficulty: ChallengeDifficulty,
    val title: String,
    val summary: String,
    val instructions: String,
    val evaluationCriteria: String,
    val estimatedMinutes: Int,
    val rewardMinutes: Int,
    val content: ChallengeContent,
) {
    /** A bank entry that cannot be graded is a bug that would pay out for nothing, so it is caught early. */
    val isWellFormed: Boolean
        get() = rewardMinutes > 0 && estimatedMinutes > 0 && when (content) {
            is ChallengeContent.MultipleChoice -> content.isValid
            is ChallengeContent.WrittenTask -> content.minWords > 0 && content.criteria.isNotEmpty()
            is ChallengeContent.TimedTask -> content.minutes > 0
        }
}

/** What the user gave back. Mirrors [ChallengeContent] one-to-one. */
sealed interface ChallengeAnswer {
    data class Choice(val selectedIndex: Int) : ChallengeAnswer
    data class Written(val text: String, val criteriaMet: List<Boolean>) : ChallengeAnswer
    data class Timed(val attested: Boolean) : ChallengeAnswer
}
