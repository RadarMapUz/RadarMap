pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "RadarMap"

include(":app")
include(":core:domain")
include(":core:crypto")
include(":core:data")
include(":core:network")
include(":core:audio")
include(":core:location")
include(":core:designsystem")
include(":core:map")
include(":feature:onboarding")
include(":feature:map")
include(":feature:search")
include(":feature:trip")
include(":feature:fines")
include(":feature:settings")
include(":widgets")
include(":auto")
