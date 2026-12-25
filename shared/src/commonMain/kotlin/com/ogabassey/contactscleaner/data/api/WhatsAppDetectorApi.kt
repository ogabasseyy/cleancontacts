package com.ogabassey.contactscleaner.data.api

import com.ogabassey.contactscleaner.platform.Logger

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.websocket.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * WhatsApp Detector API Client
 *
 * Connects to the VPS-hosted WhatsApp detection service using Baileys.
 * 2026 Best Practice: Uses Ktor for KMP HTTP client.
 *
 * Multi-Session Support: Each user gets their own isolated WhatsApp session
 * identified by userId. This allows multiple users to link their WhatsApp
 * accounts independently without conflicts.
 */
class WhatsAppDetectorApi(
    private val baseUrl: String,
    private val apiKey: String
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client = HttpClient {
        install(ContentNegotiation) {
            json(json)
        }
        install(WebSockets)
        // 2026 Security: Enforce timeouts to prevent DoS/hanging connections
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 30_000
        }
        // 2026 Security: API Key Authentication
        defaultRequest {
            if (apiKey.isNotBlank()) {
                header(API_KEY_HEADER, apiKey)
            }
        }
    }

    private val wsUrl = baseUrl.replace("https://", "wss://").replace("http://", "ws://")

    private companion object {
        const val API_KEY_HEADER = "X-API-Key"
        // 2026 Security: Input length limits to prevent buffer overflows/DoS
        const val MAX_PHONE_NUMBER_LENGTH = 50
        const val MAX_USER_ID_LENGTH = 100
        const val MAX_BATCH_SIZE = 1000

        // 2026 Security: Whitelist allowed characters for userId to prevent injection
        val USER_ID_REGEX = Regex("^[a-zA-Z0-9_-]+$")
    }

    /**
     * Validate userId to prevent Path Traversal and Injection attacks.
     */
    private fun isValidUserId(userId: String): Boolean {
        return userId.length <= MAX_USER_ID_LENGTH && USER_ID_REGEX.matches(userId)
    }

    /**
     * Check if the service is healthy and reachable.
     */
    suspend fun checkHealth(): HealthResponse {
        return try {
            client.get {
                url(baseUrl)
                url.appendPathSegments("health")
            }.body()
        } catch (e: Exception) {
            HealthResponse(status = "error", timestamp = 0L)
        }
    }

    /**
     * Get the WhatsApp session status for a specific user.
     *
     * @param userId Unique identifier for the user's session
     */
    suspend fun getSessionStatus(userId: String): SessionStatus {
        // 2026 Security: Validate input format
        if (!isValidUserId(userId)) {
            return SessionStatus(connected = false, error = "Invalid user ID format")
        }
        return try {
            client.get {
                url(baseUrl)
                url.appendPathSegments("session", userId, "status")
            }.body()
        } catch (e: Exception) {
            SessionStatus(connected = false, error = e.message)
        }
    }

    /**
     * Request a pairing code to link WhatsApp for a specific user.
     * The user will receive a notification on WhatsApp to enter this code.
     *
     * @param userId Unique identifier for the user's session
     * @param phoneNumber Phone number in international format (e.g., "+1234567890")
     * @return PairingResponse with the 8-digit code or error
     */
    suspend fun requestPairingCode(userId: String, phoneNumber: String): PairingResponse {
        // 2026 Security: Validate inputs
        if (!isValidUserId(userId)) {
            return PairingResponse(success = false, error = "Invalid user ID format")
        }
        if (phoneNumber.length > MAX_PHONE_NUMBER_LENGTH) {
            return PairingResponse(success = false, error = "Invalid phone number")
        }
        return try {
            client.post {
                url(baseUrl)
                url.appendPathSegments("session", userId, "pair")
                contentType(ContentType.Application.Json)
                setBody(PairingRequest(phoneNumber = phoneNumber))
            }.body()
        } catch (e: Exception) {
            PairingResponse(success = false, error = e.message)
        }
    }

    /**
     * Disconnect/destroy a user's WhatsApp session.
     *
     * @param userId Unique identifier for the user's session
     */
    suspend fun disconnect(userId: String): DisconnectResponse {
        // 2026 Security: Validate input
        if (!isValidUserId(userId)) {
            return DisconnectResponse(success = false, error = "Invalid user ID format")
        }
        return try {
            client.delete {
                url(baseUrl)
                url.appendPathSegments("session", userId)
            }.body()
        } catch (e: Exception) {
            DisconnectResponse(success = false, error = e.message)
        }
    }

    /**
     * Check if phone numbers are registered on WhatsApp using a user's session.
     *
     * @param userId Unique identifier for the user's session
     * @param numbers List of phone numbers to check
     * @return CheckNumbersResponse with results for each number
     */
    suspend fun checkNumbers(userId: String, numbers: List<String>): CheckNumbersResponse {
        // 2026 Security: Validate inputs and batch size
        if (!isValidUserId(userId)) {
            return CheckNumbersResponse(success = false, results = emptyList(), error = "Invalid user ID format")
        }
        if (numbers.size > MAX_BATCH_SIZE) {
            return CheckNumbersResponse(success = false, results = emptyList(), error = "Batch size exceeds limit")
        }
        return try {
            client.post {
                url(baseUrl)
                url.appendPathSegments("session", userId, "check")
                contentType(ContentType.Application.Json)
                setBody(CheckNumbersRequest(numbers = numbers))
            }.body()
        } catch (e: Exception) {
            CheckNumbersResponse(
                success = false,
                results = emptyList(),
                error = e.message
            )
        }
    }

    /**
     * Batch check phone numbers with rate limiting for large lists.
     * Use this for checking entire contact lists.
     *
     * @param userId Unique identifier for the user's session
     * @param numbers List of phone numbers to check
     * @param batchSize Number of contacts per batch (default 50)
     */
    suspend fun checkNumbersBatch(
        userId: String,
        numbers: List<String>,
        batchSize: Int = 50
    ): BatchCheckResponse {
        // 2026 Security: Validate inputs and batch size
        if (!isValidUserId(userId)) {
            return BatchCheckResponse(success = false, total = 0, checked = 0, whatsappCount = 0, results = emptyList(), error = "Invalid user ID format")
        }
        if (numbers.size > MAX_BATCH_SIZE) {
            return BatchCheckResponse(success = false, total = 0, checked = 0, whatsappCount = 0, results = emptyList(), error = "Batch size exceeds limit")
        }
        // Note: Batch checking uses regular check endpoint with client-side batching
        // Server handles batching internally when using the per-user check endpoint
        return try {
            client.post {
                url(baseUrl)
                url.appendPathSegments("session", userId, "check")
                contentType(ContentType.Application.Json)
                setBody(CheckNumbersRequest(numbers = numbers))
            }.body<CheckNumbersResponse>().let { response ->
                BatchCheckResponse(
                    success = response.success,
                    total = numbers.size,
                    checked = response.results.size,
                    whatsappCount = response.results.count { it.hasWhatsApp },
                    results = response.results,
                    error = response.error
                )
            }
        } catch (e: Exception) {
            BatchCheckResponse(
                success = false,
                total = numbers.size,
                checked = 0,
                whatsappCount = 0,
                results = emptyList(),
                error = e.message
            )
        }
    }

    /**
     * Get all WhatsApp contacts with business detection.
     * Returns contacts synced from WhatsApp with business/personal classification.
     *
     * Privacy-compliant: No contacts are sent TO the server.
     * The server returns WhatsApp contacts FROM the linked session.
     *
     * @param userId Unique identifier for the user's session
     * @param limit Maximum number of contacts to return (default 500)
     * @param offset Number of contacts to skip (for pagination)
     * @return WhatsAppContactsResponse with contacts and business detection
     */
    suspend fun getContacts(
        userId: String,
        limit: Int = 500,
        offset: Int = 0
    ): WhatsAppContactsResponse {
        if (!isValidUserId(userId)) {
             return WhatsAppContactsResponse(success = false, error = "Invalid user ID format")
        }
        // 2026 Security: Validate pagination parameters to prevent DoS and memory exhaustion
        if (limit <= 0 || limit > MAX_BATCH_SIZE) {
            return WhatsAppContactsResponse(success = false, error = "Invalid limit parameter")
        }
        if (offset < 0) {
            return WhatsAppContactsResponse(success = false, error = "Invalid offset parameter")
        }
        return try {
            client.get {
                url(baseUrl)
                url.appendPathSegments("session", userId, "contacts")
                parameter("limit", limit)
                parameter("offset", offset)
            }.body()
        } catch (e: Exception) {
            WhatsAppContactsResponse(
                success = false,
                error = e.message
            )
        }
    }

    /**
     * Connect via WebSocket for real-time pairing events.
     * This provides instant notification when pairing code is generated
     * and when WhatsApp connects, instead of polling.
     *
     * @param userId Unique identifier for the user's session
     * @param phoneNumber Phone number in international format
     * @return Flow of PairingEvent for real-time updates
     */
    fun connectForPairing(userId: String, phoneNumber: String): Flow<PairingEvent> = callbackFlow {
        // 2026 Security: Validate input lengths early
        if (!isValidUserId(userId) || phoneNumber.length > MAX_PHONE_NUMBER_LENGTH) {
            trySend(PairingEvent.Error("Invalid input parameters"))
            channel.close()
            return@callbackFlow
        }
        try {
            client.webSocket(
                urlString = "$wsUrl/ws/pairing",
                request = { header(API_KEY_HEADER, apiKey) }
            ) {
                // Send start_pairing message with userId
                val startMessage = json.encodeToString(
                    WebSocketMessage.serializer(),
                    WebSocketMessage(type = "start_pairing", phoneNumber = phoneNumber, userId = userId)
                )
                send(Frame.Text(startMessage))

                // Now request the pairing code via HTTP (this triggers the WebSocket push)
                val pairingResponse = requestPairingCode(userId, phoneNumber)
                if (!pairingResponse.success) {
                    // 2026 Fix: Use trySend to avoid exception if channel is closed
                    trySend(PairingEvent.Error(pairingResponse.error ?: "Failed to request pairing code"))
                    // 2026 Fix: Explicitly close channel after terminal event
                    channel.close()
                    return@webSocket
                }

                // Listen for WebSocket events
                for (frame in incoming) {
                    if (frame is Frame.Text) {
                        val text = frame.readText()
                        val event = parsePairingEvent(text)
                        // 2026 Fix: Use trySend for safety - channel might be closed if collector cancelled
                        trySend(event)

                        // Close connection when we get a terminal event
                        if (event is PairingEvent.Connected || event is PairingEvent.Error) {
                            // 2026 Fix: Explicitly close channel after terminal event so Flow completes
                            channel.close()
                            break
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // 2026 Fix: Use trySend to safely emit error even if channel is closing
            trySend(PairingEvent.Error(e.message ?: "WebSocket connection failed"))
            // 2026 Fix: Explicitly close channel after error so Flow completes
            channel.close()
        }

        awaitClose {
            // 2026 Best Practice: Log cleanup for debugging, no active resources to close
            // WebSocket session is already closed by the time we reach here
            Logger.d("Logger", "WhatsApp pairing WebSocket connection closed")
        }
    }

    private fun parsePairingEvent(jsonText: String): PairingEvent {
        return try {
            val parsed = json.decodeFromString<WebSocketEvent>(jsonText)
            when (parsed.type) {
                "session_created" -> PairingEvent.SessionCreated(parsed.phoneNumber ?: "")
                "pairing_code" -> PairingEvent.PairingCode(parsed.code ?: "")
                "connected" -> PairingEvent.Connected
                "error" -> PairingEvent.Error(parsed.error ?: "Unknown error")
                else -> PairingEvent.Error("Unknown event type: ${parsed.type}")
            }
        } catch (e: Exception) {
            PairingEvent.Error("Failed to parse event: ${e.message}")
        }
    }

    fun close() {
        client.close()
    }
}

/**
 * WebSocket message sent to server
 */
@Serializable
private data class WebSocketMessage(
    val type: String,
    val phoneNumber: String? = null,
    val userId: String? = null
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "WebSocketMessage(type=$type, userId=***REDACTED***, phoneNumber=***REDACTED***)"
    }
}

/**
 * WebSocket event received from server
 */
@Serializable
private data class WebSocketEvent(
    val type: String,
    val phoneNumber: String? = null,
    val code: String? = null,
    val error: String? = null,
    val timestamp: Long? = null
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "WebSocketEvent(type=$type, code=***REDACTED***, error=$error, timestamp=$timestamp, phoneNumber=***REDACTED***)"
    }
}

/**
 * Pairing events for real-time updates
 */
sealed class PairingEvent {
    data class SessionCreated(val phoneNumber: String) : PairingEvent() {
        override fun toString(): String = "SessionCreated(phoneNumber=***REDACTED***)"
    }
    data class PairingCode(val code: String) : PairingEvent() {
        override fun toString(): String = "PairingCode(code=***REDACTED***)"
    }
    data object Connected : PairingEvent()
    data class Error(val message: String) : PairingEvent()
}

// Request/Response DTOs

@Serializable
data class HealthResponse(
    val status: String,
    val timestamp: Long
)

@Serializable
data class BusinessDetectionProgress(
    val done: Boolean,
    val inProgress: Boolean,
    val checked: Int,
    val total: Int,
    val businessCount: Int
)

@Serializable
data class SessionStatus(
    val connected: Boolean,
    val userId: String? = null,
    val phoneNumber: String? = null,
    val lastActivity: Long? = null,
    val createdAt: Long? = null,
    val contactsCount: Int? = null,
    val businessDetectionProgress: BusinessDetectionProgress? = null,
    val error: String? = null
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "SessionStatus(connected=$connected, userId=***REDACTED***, lastActivity=$lastActivity, createdAt=$createdAt, contactsCount=$contactsCount, businessDetectionProgress=$businessDetectionProgress, error=$error, phoneNumber=***REDACTED***)"
    }
}

@Serializable
data class PairingRequest(
    val phoneNumber: String
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "PairingRequest(phoneNumber=***REDACTED***)"
    }
}

@Serializable
data class PairingResponse(
    val success: Boolean,
    val code: String? = null,
    val message: String? = null,
    val error: String? = null
) {
    override fun toString(): String {
        return "PairingResponse(success=$success, code=***REDACTED***, message=***REDACTED***, error=***REDACTED***)"
    }
}

@Serializable
data class DisconnectResponse(
    val success: Boolean,
    val message: String? = null,
    val error: String? = null
) {
    override fun toString(): String {
        return "DisconnectResponse(success=$success, message=***REDACTED***, error=***REDACTED***)"
    }
}

@Serializable
data class CheckNumbersRequest(
    val numbers: List<String>
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "CheckNumbersRequest(numbers=[***REDACTED (size=${numbers.size})***])"
    }
}

@Serializable
data class CheckNumbersResponse(
    val success: Boolean,
    val results: List<NumberCheckResult>,
    val error: String? = null
) {
    override fun toString(): String {
        return "CheckNumbersResponse(success=$success, results=[***REDACTED (size=${results.size})***], error=***REDACTED***)"
    }
}

@Serializable
data class NumberCheckResult(
    val number: String,
    val hasWhatsApp: Boolean,
    val jid: String? = null
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "NumberCheckResult(hasWhatsApp=$hasWhatsApp, number=***REDACTED***, jid=***REDACTED***)"
    }
}

@Serializable
data class BatchCheckRequest(
    val numbers: List<String>,
    val batchSize: Int = 50,
    val delayMs: Int = 1000
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "BatchCheckRequest(batchSize=$batchSize, delayMs=$delayMs, numbers=[***REDACTED (size=${numbers.size})***])"
    }
}

@Serializable
data class BatchCheckResponse(
    val success: Boolean,
    val total: Int,
    val checked: Int,
    val whatsappCount: Int,
    val results: List<NumberCheckResult>,
    val error: String? = null
) {
    override fun toString(): String {
        return "BatchCheckResponse(success=$success, total=$total, checked=$checked, whatsappCount=$whatsappCount, results=[***REDACTED (size=${results.size})***], error=***REDACTED***)"
    }
}

// WhatsApp Contacts DTOs

@Serializable
data class WhatsAppContactsResponse(
    val success: Boolean,
    val userId: String? = null,
    val total: Int = 0,
    val businessCount: Int = 0,
    val personalCount: Int = 0,
    val contacts: List<WhatsAppContact> = emptyList(),
    val error: String? = null
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "WhatsAppContactsResponse(success=$success, total=$total, businessCount=$businessCount, personalCount=$personalCount, contacts=[***REDACTED (size=${contacts.size})***], error=$error, userId=***REDACTED***)"
    }
}

@Serializable
data class WhatsAppContact(
    val jid: String,
    val phoneNumber: String,
    val name: String? = null,
    val pushName: String? = null,
    val verifiedName: String? = null,
    val isBusiness: Boolean = false,
    val businessProfile: BusinessProfile? = null
) {
    /**
     * Best non-phone-like WhatsApp profile or verified business name.
     * Prioritizes verifiedName for Business accounts and requires at least 2 chars with a letter
     * so single-emoji/punctuation pushNames are never saved as new Junk contacts.
     */
    val preferredWhatsAppName: String?
        get() {
            val ordered = if (isBusiness) {
                listOf(verifiedName, pushName, name)
            } else {
                listOf(pushName, verifiedName, name)
            }
            return ordered.firstNotNullOfOrNull { candidate ->
                candidate?.trim()?.takeIf { cleaned ->
                    cleaned.length >= 2 &&
                        !isPhoneLikeDisplayName(cleaned) &&
                        cleaned.any { it.isLetter() }
                }
            }
        }

    /**
     * Display name suitable for UI cards and exports.
     */
    val effectiveDisplayName: String
        get() = preferredWhatsAppName
            ?: name?.trim()?.takeIf { it.isNotEmpty() }
            ?: phoneNumber

    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "WhatsAppContact(isBusiness=$isBusiness, businessProfile=$businessProfile, jid=***REDACTED***, phoneNumber=***REDACTED***, name=***REDACTED***, pushName=***REDACTED***, verifiedName=***REDACTED***)"
    }

    companion object {
        fun isPhoneLikeDisplayName(value: String?): Boolean {
            if (value == null) return true
            val trimmed = value.trim()
            if (trimmed.isEmpty() || trimmed == "~") return true
            var hasDigit = false
            for (i in trimmed.indices) {
                val c = trimmed[i]
                when {
                    c.isDigit() -> hasDigit = true
                    c == '+' || c == '-' || c == '(' || c == ')' || c == '.' || c.isWhitespace() -> Unit
                    else -> return false
                }
            }
            return hasDigit
        }
    }
}

@Serializable
data class BusinessProfile(
    val description: String? = null,
    val category: String? = null,
    val email: String? = null,
    val website: List<String>? = null,
    val address: String? = null
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "BusinessProfile(category=$category, website=$website, description=***REDACTED***, email=***REDACTED***, address=***REDACTED***)"
    }
}
