import org.gradle.api.initialization.resolve.RepositoriesMode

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

rootProject.name = "ReVenera-Android"

include(":app")
include(":testing:source")
include(
    ":core:model",
    ":core:rustbridge",
    ":core:common",
    ":core:database",
    ":core:datastore",
    ":core:network",
    ":core:jsengine",
    ":core:image",
    ":core:storage",
    ":core:designsystem",
)
include(
    ":feature:home",
    ":feature:explore",
    ":feature:search",
    ":feature:details",
    ":feature:reader",
    ":feature:favorites",
    ":feature:library",
    ":feature:sources",
    ":feature:follow",
    ":feature:settings",
)
