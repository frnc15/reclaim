package com.reclaim.core.enforcement

import javax.inject.Qualifier

/** Ties the enforcement loop's long-lived coroutines to one scope that a test can replace. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class EnforcementScope
