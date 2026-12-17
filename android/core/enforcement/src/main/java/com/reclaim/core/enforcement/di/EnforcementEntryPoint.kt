package com.reclaim.core.enforcement.di

import com.reclaim.core.data.inventory.AppInventory
import com.reclaim.core.data.usage.UsageStatsGateway
import com.reclaim.core.domain.engine.EnforcementCoordinator
import com.reclaim.core.domain.repository.ChallengeRepository
import com.reclaim.core.domain.repository.EnforcementStore
import com.reclaim.core.enforcement.EnforcementEngine
import com.reclaim.core.enforcement.EnforcementStatusProbe
import com.reclaim.core.enforcement.InterventionNotifier
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * How the worker and the boot receiver reach their dependencies.
 *
 * `@AndroidEntryPoint` covers activities, services and the accessibility service; a `CoroutineWorker`
 * instantiated by WorkManager is not one of them, and pulling in the whole hilt-work module to solve it
 * adds a factory, an initializer, and a second place where injection can fail at 2 AM. An entry point is
 * the same graph, read directly.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface EnforcementEntryPoint {

    fun coordinator(): EnforcementCoordinator
    fun store(): EnforcementStore
    fun challenges(): ChallengeRepository
    fun gateway(): UsageStatsGateway
    fun inventory(): AppInventory
    fun notifier(): InterventionNotifier
    fun engine(): EnforcementEngine
    fun probe(): EnforcementStatusProbe
}
