package com.reclaim.core.enforcement.di

import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.domain.engine.EnforcementCoordinator
import com.reclaim.core.domain.repository.EnforcementStore
import com.reclaim.core.enforcement.EnforcementScope
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Module
@InstallIn(SingletonComponent::class)
object EnforcementModule {

    /**
     * The domain layer stays framework-free, so the wiring for its entry point lives here rather than as
     * an annotation inside [EnforcementCoordinator].
     */
    @Provides
    @Singleton
    fun provideCoordinator(store: EnforcementStore, clock: ReclaimClock) =
        EnforcementCoordinator(store, clock)

    @Provides
    @EnforcementScope
    fun provideEnforcementScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
