package com.reclaim.core.domain.repository

import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeAttempt
import com.reclaim.core.domain.model.DayKey
import kotlinx.coroutines.flow.Flow

/**
 * Where challenge content comes from.
 *
 * One method, and it is a port on purpose: the shipped offline bank implements it today, and an
 * AI-generated source can implement the same thing later without the reward path, the ledger or the wall
 * learning that the content got smarter.
 */
interface ChallengeSource {
    suspend fun challenges(): List<Challenge>
}

/** History of what was attempted, which is also what stops the same question being paid for twice. */
interface ChallengeRepository {

    suspend fun record(attempt: ChallengeAttempt)

    suspend fun attemptsOnDay(dayKey: DayKey): List<ChallengeAttempt>

    /** Ids already passed today. Replaying a known question earns nothing a second time. */
    suspend fun completedIdsOnDay(dayKey: DayKey): Set<String>

    fun recentAttempts(limit: Int): Flow<List<ChallengeAttempt>>

    suspend fun pruneHistory(oldestDayKey: DayKey)
}
