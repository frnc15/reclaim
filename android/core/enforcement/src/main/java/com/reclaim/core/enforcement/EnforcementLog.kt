package com.reclaim.core.enforcement

import android.util.Log

/**
 * One tag for the whole enforcement loop, so `adb logcat -s Reclaim` is enough to answer "did the
 * decision happen and what was it".
 *
 * Verbose lines are compiled out of release builds: this app logs package names and allowance numbers,
 * and there is no reason to put a person's usage pattern in the system log of a production install.
 * Warnings stay, because a failure to start the service or attach a wall is the kind of thing a support
 * conversation needs.
 */
object EnforcementLog {
    const val TAG = "Reclaim"

    fun detail(message: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, message)
    }

    /** Anything the enforcement loop decided, kept in release builds too. */
    fun decision(message: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, message)
    }

    fun warn(message: String, error: Throwable? = null) = Log.w(TAG, message, error)
}
