package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.repository.ChallengeSource

/**
 * The bank plus today's generated questions, as one list.
 *
 * Generated items are seeded from the day rather than the clock, so twelve new questions appear each
 * morning and the same twelve stay put all day. Regenerating on every call would let someone reload the
 * screen until an easy one surfaced.
 */
class ChallengeCatalogue(
    private val bank: ChallengeSource,
    private val generators: ChallengeGenerators = ChallengeGenerators(),
    private val generatedPerDay: Int = GENERATED_PER_DAY,
) {

    suspend fun forDay(dayKey: DayKey): List<Challenge> =
        bank.challenges() + generators.generate(seed(dayKey), generatedPerDay)

    private fun seed(dayKey: DayKey): Long = (dayKey.iso.hashCode().toLong() shl 16) xor GENERATED_MIX

    private companion object {
        const val GENERATED_PER_DAY = 12
        const val GENERATED_MIX = -7046029254386353131L
    }
}
