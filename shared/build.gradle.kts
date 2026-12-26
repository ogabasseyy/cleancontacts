import java.util.Properties
import java.io.File

// Load local.properties or env vars
val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProperties.load(it) }
}

fun readConfigProperty(name: String): String? =
    localProperties.getProperty(name)?.trim()?.removeSurrounding("\"")?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(name)?.trim()?.removeSurrounding("\"")?.trim()?.takeIf { it.isNotEmpty() }

val waApiKey = readConfigProperty("WHATSAPP_DETECTOR_API_KEY") ?: ""
val waBaseUrl = readConfigProperty("WHATSAPP_DETECTOR_BASE_URL") ?: "https://api.contactscleaner.tech"
val rcApiKey = readConfigProperty("REVENUECAT_API_KEY") ?: ""
val rcAndroidApiKey = readConfigProperty("REVENUECAT_ANDROID_API_KEY") ?: rcApiKey
val rcIosApiKey = readConfigProperty("REVENUECAT_IOS_API_KEY") ?: rcApiKey

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // 2026 AGP 9.0: New KMP-native Android library plugin
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

val secretsDir = layout.buildDirectory.dir("generated/secrets/kotlin")

val generateSecrets = tasks.register("generateSecrets") {
    val apiKey = waApiKey
    val baseUrl = waBaseUrl
    val revenueCatKey = rcApiKey
    val revenueCatAndroidKey = rcAndroidApiKey
    val revenueCatIosKey = rcIosApiKey
    val outputDir = secretsDir.get().asFile
    inputs.property("apiKey", apiKey)
    inputs.property("baseUrl", baseUrl)
    inputs.property("revenueCatKey", revenueCatKey)
    inputs.property("revenueCatAndroidKey", revenueCatAndroidKey)
    inputs.property("revenueCatIosKey", revenueCatIosKey)
    outputs.dir(outputDir)

    doLast {
        fun escapeKotlinStringLiteral(value: String): String =
            value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("$", "\\$")
                .replace("\r", "\\r")
                .replace("\n", "\\n")

        val escapedApiKey = escapeKotlinStringLiteral(apiKey)
        val escapedBaseUrl = escapeKotlinStringLiteral(baseUrl)
        val escapedRevenueCatKey = escapeKotlinStringLiteral(revenueCatKey)
        val escapedRevenueCatAndroidKey = escapeKotlinStringLiteral(revenueCatAndroidKey)
        val escapedRevenueCatIosKey = escapeKotlinStringLiteral(revenueCatIosKey)
        val file = File(outputDir, "com/ogabassey/contactscleaner/platform/Secrets.kt")
        file.parentFile.mkdirs()
        file.writeText(
            listOf(
                "package com.ogabassey.contactscleaner.platform",
                "",
                "internal object Secrets {",
                "    const val WHATSAPP_DETECTOR_API_KEY = \"$escapedApiKey\"",
                "    const val WHATSAPP_DETECTOR_BASE_URL = \"$escapedBaseUrl\"",
                "    const val REVENUECAT_API_KEY = \"$escapedRevenueCatKey\"",
                "    const val REVENUECAT_ANDROID_API_KEY = \"$escapedRevenueCatAndroidKey\"",
                "    const val REVENUECAT_IOS_API_KEY = \"$escapedRevenueCatIosKey\"",
                "}",
                ""
            ).joinToString("\n")
        )
    }
}

kotlin {
    // 2026 Kotlin KMP: use the current Android target DSL
    android {
        namespace = "com.ogabassey.contactscleaner.shared"
        compileSdk {
            version = release(37) {
                minorApiLevel = 1
            }
        }
        minSdk = 26
        withHostTest {}
    }

    // 2026 Best Practice: Suppress expect/actual beta warning across all targets
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            // Coroutines
            implementation(libs.kotlinx.coroutines.core)

            // Serialization
            implementation(libs.kotlinx.serialization.json)

            // Datetime
            implementation(libs.kotlinx.datetime)

            // Koin DI
            implementation(libs.koin.core)

            // Room KMP
            implementation(libs.androidx.room.runtime)
            implementation(libs.androidx.room.paging)
            implementation(libs.sqlite.bundled)

            // Paging KMP
            implementation(libs.androidx.paging.common)

            // Multiplatform Settings
            implementation(libs.multiplatform.settings)
            implementation(libs.multiplatform.settings.coroutines)

            // Ktor HTTP Client (for WhatsApp API)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)

            // RevenueCat KMP (in-app purchases - await functions included in core)
            implementation(libs.purchases.kmp.core)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        androidMain {
            dependencies {
                // Android-specific Koin
                implementation(libs.koin.android)

                // Android Coroutines
                implementation(libs.kotlinx.coroutines.android)

                // Phone number formatting
                implementation(libs.libphonenumber)

                // Ktor CIO engine for Android
                implementation(libs.ktor.client.cio)
            }
        }

        iosMain.dependencies {
            // Ktor Darwin engine for iOS
            implementation(libs.ktor.client.darwin)
        }

        // 2026 Security Fix: Make Secrets available to all targets
        commonMain {
            kotlin.srcDir(secretsDir)
        }
    }

    // iOS targets (linked via :composeApp static framework)
    iosArm64()
    iosSimulatorArm64()
}

// 2026 AGP 9.0: Configure JVM target for all JVM/Android Kotlin compilations
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Ensure all Kotlin compilations (JVM/Android, Native, Common metadata) depend on generated secrets
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    dependsOn(generateSecrets)
}

// 2026 Fix: Ensure KSP tasks depend on generated secrets
tasks.configureEach {
    if (name.startsWith("ksp")) {
        dependsOn(generateSecrets)
    }
}


// Room KMP configuration
room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    // Room KSP for all targets
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
    add("kspIosArm64", libs.androidx.room.compiler)
}
