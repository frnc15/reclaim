package com.reclaim.core.data.di

import android.content.Context
import androidx.room.Room
import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.data.local.ReclaimDatabase
import com.reclaim.core.data.repository.RoomEnforcementStore
import com.reclaim.core.data.time.AndroidTimeSource
import com.reclaim.core.domain.repository.EnforcementStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CoreDataModule {

    /**
     * No destructive-migration fallback: an unexpected schema change must fail loudly during
     * development rather than silently wipe the allowance ledger on someone's phone.
     */
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReclaimDatabase =
        Room.databaseBuilder(context, ReclaimDatabase::class.java, ReclaimDatabase.NAME)
            .addMigrations(ReclaimDatabase.MIGRATION_1_2)
            .build()

    @Provides
    fun provideAppPolicyDao(db: ReclaimDatabase): com.reclaim.core.data.local.AppPolicyDao = db.appPolicyDao()

    @Provides
    fun provideUsageDao(db: ReclaimDatabase): com.reclaim.core.data.local.UsageDao = db.usageDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CoreDataBindings {

    @Binds
    @Singleton
    abstract fun bindEnforcementStore(impl: RoomEnforcementStore): EnforcementStore

    @Binds
    @Singleton
    abstract fun bindClock(impl: AndroidTimeSource): ReclaimClock
}
