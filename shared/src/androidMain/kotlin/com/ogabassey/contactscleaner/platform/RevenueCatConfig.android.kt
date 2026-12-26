package com.ogabassey.contactscleaner.platform

/**
 * Android RevenueCat configuration.
 *
 * The API key can be configured via environment variable (REVENUECAT_API_KEY)
 * or uses the default value. For CI/CD, set the environment variable.
 *
 * Note: RevenueCat public API keys are safe to embed in client apps.
 * The server/secret key should never be in source code.
 */
actual object RevenueCatConfig {
    private fun String?.validAndroidKey(): String? =
        this?.trim()?.removeSurrounding("\"")?.trim()
            ?.takeIf { it.isNotBlank() && !it.startsWith("appl_") }

    actual val apiKey: String = run {
        // Prefer platform-specific compile-time secret, then shared compile-time secret,
        // then runtime env (JVM unit tests), then default Google Play public key.
        Secrets.REVENUECAT_ANDROID_API_KEY.validAndroidKey()
            ?: Secrets.REVENUECAT_API_KEY.validAndroidKey()
            ?: System.getenv("REVENUECAT_ANDROID_API_KEY").validAndroidKey()
            ?: System.getenv("REVENUECAT_API_KEY").validAndroidKey()
            ?: "goog_LygFhrickDOqQmVhowvVQTzfvSv"
    }

    // Must match entitlement ID in RevenueCat dashboard
    actual val premiumEntitlementId: String = "Contacts Cleaner Pro"

    // Defensive validation: Currently unreachable due to hardcoded fallback,
    // but kept as a safety check in case the fallback is removed or changed
    // to null/empty in the future. Ensures apiKey is never a placeholder.
    init {
        if (apiKey.contains("YOUR_REVENUECAT") || apiKey.isEmpty()) {
            throw IllegalStateException(
                "RevenueCat API key not configured. " +
                "Set REVENUECAT_API_KEY environment variable or update the default value."
            )
        }
    }
}
