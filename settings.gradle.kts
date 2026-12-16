pluginManagement {
    repositories {
        // Avoid probing Google for Kotlin artifacts on Xcode Cloud (connection resets).
        if (providers.environmentVariable("CI_XCODEBUILD_ACTION").orNull == "archive") {
            mavenCentral()
            google()
        } else {
            google()
            maven {
                name = "GoogleMavenCentralMirror"
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
                mavenContent { releasesOnly() }
            }
            mavenCentral()
        }
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Avoid probing Google for Kotlin artifacts on Xcode Cloud (connection resets).
        if (providers.environmentVariable("CI_XCODEBUILD_ACTION").orNull == "archive") {
            mavenCentral()
            google()
        } else {
            google()
            maven {
                name = "GoogleMavenCentralMirror"
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
                mavenContent { releasesOnly() }
            }
            mavenCentral()
        }
    }
}

rootProject.name = "ContactsCleaner"

// KMP Modules (2026 Best Practice)
include(":shared")
include(":composeApp")

// Platform-specific app modules
include(":androidApp")
