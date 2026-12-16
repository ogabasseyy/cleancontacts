pluginManagement {
    repositories {
        val archive = providers.environmentVariable("CI_XCODEBUILD_ACTION").orNull == "archive"
        google {
            // Avoid Google probes for Kotlin while keeping Android tooling on Google.
            if (archive) content { excludeGroupByRegex("org[.]jetbrains([.].*)?") }
        }
        if (!archive) {
            maven {
                name = "GoogleMavenCentralMirror"
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
                mavenContent { releasesOnly() }
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val archive = providers.environmentVariable("CI_XCODEBUILD_ACTION").orNull == "archive"
        google {
            // Avoid Google probes for Kotlin while keeping Android tooling on Google.
            if (archive) content { excludeGroupByRegex("org[.]jetbrains([.].*)?") }
        }
        if (!archive) {
            maven {
                name = "GoogleMavenCentralMirror"
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
                mavenContent { releasesOnly() }
            }
        }
        mavenCentral()
    }
}

rootProject.name = "ContactsCleaner"

// KMP Modules (2026 Best Practice)
include(":shared")
include(":composeApp")

// Platform-specific app modules
include(":androidApp")
