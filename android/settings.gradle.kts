// No toolchain resolver plugin: nothing in the build requests a Java toolchain, so Gradle runs on
// the JDK that starts it (21) instead of downloading one, and CI does not have to fetch a plugin
// from the portal before it can configure anything. Add foojay-resolver-convention back the day a
// `java { toolchain { ... } }` block appears.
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

rootProject.name = "Aztarna"
include(":app")
