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

rootProject.name = "opdapk"

include(":app")
include(":core:model")
include(":core:network")
include(":core:data")
include(":core:designsystem")
include(":core:connect")
include(":core:voice")
include(":feature:studio")
include(":feature:design")
include(":feature:pipeline")
include(":feature:library")

// OPD Code: the standalone coding app. It shares :core:designsystem, :core:connect and :core:voice, and nothing else.
include(":coder")
