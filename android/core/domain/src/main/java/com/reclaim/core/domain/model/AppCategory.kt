package com.reclaim.core.domain.model

/**
 * Categorisation decides defaults, not enforcement: an app is only restricted when the user opts
 * it in. Treating everything that is not "productive" as a problem to solve is exactly the framing
 * this product is meant to avoid.
 */
enum class AppCategory {
    PRODUCTIVE,
    EDUCATIONAL,
    SOCIAL_MEDIA,
    ENTERTAINMENT,
    OTHER,
    ;

    /** Categories the onboarding flow suggests for management. */
    val suggestedManaged: Boolean
        get() = this == SOCIAL_MEDIA || this == ENTERTAINMENT

    /** Categories that draw on the aggregate entertainment budget, when one is configured. */
    val countsAsEntertainment: Boolean
        get() = this == SOCIAL_MEDIA || this == ENTERTAINMENT
}
