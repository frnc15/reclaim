package com.reclaim.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Injected so repositories and workers stay testable without a static dispatcher call. */
interface ReclaimDispatchers {
    val io: CoroutineDispatcher
    val computation: CoroutineDispatcher
    val main_immediate: CoroutineDispatcher

    companion object {
        val Default = object : ReclaimDispatchers {
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val computation: CoroutineDispatcher = Dispatchers.Default
            override val main_immediate: CoroutineDispatcher = Dispatchers.Main.immediate
        }
    }
}
