package com.ogabassey.contactscleaner.ui.dashboard

@androidx.compose.runtime.Composable
internal actual fun installedVersion(): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return androidx.compose.runtime.remember(context) {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"
    }
}

@androidx.compose.runtime.Composable
internal actual fun isBetaChannel(): Boolean {
    val version = installedVersion()
    return androidx.compose.runtime.remember(version) {
        version.contains("-beta", ignoreCase = true) ||
            version.contains("-alpha", ignoreCase = true) ||
            version.contains("-internal", ignoreCase = true)
    }
}
