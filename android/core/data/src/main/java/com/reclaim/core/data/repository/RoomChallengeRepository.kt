package com.reclaim.core.data.repository

import com.reclaim.core.data.local.ChallengeDao
import com.reclaim.core.data.local.ChallengeAttemptEntity
import com.reclaim.core.data.local.ReclaimDatabase
import com.reclaim.core.data.local.toDomain
import com.reclaim.core.data.local.toEntity
import com.reclaim.core.domain.model.AttemptOutcome
import com.reclaim.core.domain.model.ChallengeAttempt
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.repository.ChallengeRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Challenge history, straight from Room with no cache in front of it.
 *
 * The earn screen asks "what has already been paid for today" before it offers anything, and a cached
 * answer there is a question that can be answered twice. The query is an indexed lookup over one day's
 * rows, which is cheaper than the bookkeeping needed to keep a cache honest.
 */
@Singleton
class RoomChallengeRepository @Inject constructor(
    database: ReclaimDatabase,
) : ChallengeRepository {

    private val attempts: ChallengeDao = database.challengeDao()

    override suspend fun record(attempt: ChallengeAttempt) {
        attempts.insert(attempt.toEntity())
    }

    override suspend fun attemptsOnDay(dayKey: DayKey): List<ChallengeAttempt> =
        attempts.forDay(dayKey.iso).map(ChallengeAttemptEntity::toDomain)

    override suspend fun completedIdsOnDay(dayKey: DayKey): Set<String> =
        attempts.challengeIdsWithOutcome(dayKey.iso, AttemptOutcome.PASSED.name).toSet()

    override fun recentAttempts(limit: Int): Flow<List<ChallengeAttempt>> =
        attempts.observeRecent(limit).map { rows -> rows.map { it.toDomain() } }

    override suspend fun pruneHistory(oldestDayKey: DayKey) {
        attempts.deleteOlderThan(oldestDayKey.iso)
    }
}
