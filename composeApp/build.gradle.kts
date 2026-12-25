plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // 2026 AGP 9.0: New KMP-native Android library plugin
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    // 2026 Kotlin KMP: use the current Android target DSL
    android {
        namespace = "com.ogabassey.contactscleaner.composeapp"
        compileSdk {
            version = release(37) {
                minorApiLevel = 1
            }
        }
        minSdk = 26
        withHostTest {}
        // Required for CMP resources with AGP 9 KMP library plugin (CMP-9547)
        androidResources { enable = true }
    }

    // 2026 Best Practice: Suppress expect/actual beta warning across all targets
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    // iOS targets with 2026 Best Practice compiler flags
    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "composeApp"
            isStatic = true
            binaryOption("bundleId", "com.ogabassey.contactscleaner.composeapp")
        }
    }

    sourceSets {
        commonMain.dependencies {
            // Shared module
            implementation(project(":shared"))

            // Compose Multiplatform (explicit Maven coordinates)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.material.icons.core)
            implementation(libs.compose.ui)
            implementation(libs.compose.ui.tooling.preview)

            // Paging KMP
            implementation(libs.androidx.paging.common)
            implementation(libs.androidx.paging.compose)

            // Navigation - JetBrains Compose Multiplatform version
            implementation(libs.navigation.compose.multiplatform)

            // Lifecycle ViewModel Compose
            implementation(libs.lifecycle.viewmodel.compose)

            // Koin Compose
            implementation(libs.koin.core)
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)

            // Coroutines
            implementation(libs.kotlinx.coroutines.core)

            // Serialization (for navigation)
            implementation(libs.kotlinx.serialization.json)

            // DateTime for KMP
            implementation(libs.kotlinx.datetime)

            // Multiplatform Settings (for WhatsApp device ID)
            implementation(libs.multiplatform.settings)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }

        androidMain.dependencies {
            // Android-specific Compose
            implementation(libs.compose.ui.tooling.preview)
            implementation(libs.androidx.activity.compose)

            // Accompanist Permissions
            implementation(libs.accompanist.permissions)

            // Android Koin
            implementation(libs.koin.android)
        }

        iosMain.dependencies {
            // iOS-specific dependencies
        }
    }
}

// CMP Resources: Ensure Compose resources are packaged for Android
compose.resources {
    publicResClass = true
    packageOfResClass = "contactscleaner.composeapp.generated.resources"
    generateResClass = always
}

// 2026 AGP 9.0: Configure JVM target for all Kotlin compilations

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
