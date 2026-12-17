package com.reclaim.core.data.di

import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.data.challenge.AssetChallengeSource
import com.reclaim.core.data.repository.RoomChallengeRepository
import com.reclaim.core.domain.engine.ChallengeCatalogue
import com.reclaim.core.domain.engine.ChallengeService
import com.reclaim.core.domain.engine.EnforcementCoordinator
import com.reclaim.core.domain.repository.ChallengeRepository
import com.reclaim.core.domain.repository.ChallengeSource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ChallengeModule {

    /**
     * Domain stays framework-free, so the challenge entry point is wired here exactly the way
     * [EnforcementCoordinator] is wired in the enforcement module.
     */
    @Provides
    @Singleton
    fun provideCatalogue(bank: ChallengeSource) = ChallengeCatalogue(bank)

    @Provides
    @Singleton
    fun provideChallengeService(
        coordinator: EnforcementCoordinator,
        repository: ChallengeRepository,
        catalogue: ChallengeCatalogue,
        clock: ReclaimClock,
    ) = ChallengeService(coordinator, repository, catalogue, clock)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ChallengeBindings {

    @Binds
    @Singleton
    abstract fun bindChallengeSource(impl: AssetChallengeSource): ChallengeSource

    @Binds
    @Singleton
    abstract fun bindChallengeRepository(impl: RoomChallengeRepository): ChallengeRepository
}
