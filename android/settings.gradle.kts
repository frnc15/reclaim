pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "reclaim-android"

include(":app")
include(":core:common")
include(":core:domain")
include(":core:data")
include(":core:designsystem")
include(":core:enforcement")
