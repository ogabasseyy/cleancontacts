package com.ogabassey.contactscleaner.platform

import platform.Foundation.NSBundle

/**
 * iOS WhatsApp Detector configuration.
 *
 * The API key can be configured via Info.plist (WHATSAPP_DETECTOR_API_KEY) or falls back
 * to the default value. For different environments, override via Info.plist.
 */
actual object WhatsAppDetectorConfig {
    private fun String?.validPlistValue(): String? =
        this?.trim()?.removeSurrounding("\"")?.trim()
            ?.takeIf { it.isNotBlank() && !it.startsWith("$(") }

    actual val apiKey: String = run {
        val plistKey = (NSBundle.mainBundle.objectForInfoDictionaryKey("WHATSAPP_DETECTOR_API_KEY") as? String)
            .validPlistValue()
        plistKey ?: Secrets.WHATSAPP_DETECTOR_API_KEY
    }

    actual val baseUrl: String = run {
        val plistUrl = (NSBundle.mainBundle.objectForInfoDictionaryKey("WHATSAPP_DETECTOR_BASE_URL") as? String)
            .validPlistValue()
        plistUrl ?: Secrets.WHATSAPP_DETECTOR_BASE_URL
    }

    actual val isConfigured: Boolean = apiKey.isNotBlank() && baseUrl.isNotBlank()
}
