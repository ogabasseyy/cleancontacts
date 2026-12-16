pluginManagement {
    repositories {
        google()
        // Xcode Cloud resets mirror downloads. Keep the mirror for shared local IPs.
        if (providers.environmentVariable("CI_XCODEBUILD_ACTION").orNull != "archive") {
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
        google()
        // Xcode Cloud resets mirror downloads. Keep the mirror for shared local IPs.
        if (providers.environmentVariable("CI_XCODEBUILD_ACTION").orNull != "archive") {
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
