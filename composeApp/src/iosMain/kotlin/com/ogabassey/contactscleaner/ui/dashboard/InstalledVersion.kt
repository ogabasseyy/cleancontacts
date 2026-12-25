package com.ogabassey.contactscleaner.ui.dashboard

@androidx.compose.runtime.Composable
internal actual fun installedVersion(): String =
    platform.Foundation.NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String
        ?: "Unknown"

@androidx.compose.runtime.Composable
internal actual fun isBetaChannel(): Boolean {
    val channel = (platform.Foundation.NSBundle.mainBundle
        .objectForInfoDictionaryKey("RELEASE_CHANNEL") as? String)
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.startsWith("$(") }
        ?: "production"
    return !channel.equals("production", ignoreCase = true)
}
