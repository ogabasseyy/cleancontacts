package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.BusinessProfile
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WhatsAppCloudSuitePlannerTest {

    private fun localContact(
        id: Long,
        displayName: String?,
        rawNumbers: String,
        normalizedNumber: String? = null,
        rawEmails: String = "",
        accountType: String? = "com.google",
        accountName: String? = "user@gmail.com",
        isSensitive: Boolean = false
    ) = LocalContact(
        id = id,
        displayName = displayName,
        normalizedNumber = normalizedNumber,
        rawNumbers = rawNumbers,
        rawEmails = rawEmails,
        isWhatsApp = true,
        isTelegram = false,
        accountType = accountType,
        accountName = accountName,
        isJunk = false,
        junkType = null,
        duplicateType = null,
        isFormatIssue = false,
        detectedRegion = "NG",
        isSensitive = isSensitive,
        lastSynced = 1_700_000_000_000L
    )

    @Test
    fun `detects generic placeholder nicknames and protects fuller human names`() {
        val locals = listOf(
            localContact(1L, "Customer 2", "08031234567"),
            localContact(2L, "IG Tailor", "+2348098765432"),
            localContact(3L, "Chinedu Okafor", "+2348055551111"),
            localContact(4L, "+2348077778888", "+2348077778888") // Number-only -> handled by NameSyncPlanner
        )

        val waContacts = listOf(
            WhatsAppContact(
                jid = "2348031234567@s.whatsapp.net",
                phoneNumber = "+2348031234567",
                pushName = "Amina Bello"
            ),
            WhatsAppContact(
                jid = "2348098765432@s.whatsapp.net",
                phoneNumber = "+2348098765432",
                verifiedName = "Zara Couture Lagos",
                isBusiness = true
            ),
            WhatsAppContact(
                jid = "2348055551111@s.whatsapp.net",
                phoneNumber = "+2348055551111",
                pushName = "Chinedu"
            ),
            WhatsAppContact(
                jid = "2348077778888@s.whatsapp.net",
                phoneNumber = "+2348077778888",
                pushName = "Tunde Bakare"
            )
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = locals
        )

        assertEquals(2, plan.nicknameUpgrades.size)
        assertEquals(2, plan.genericPlaceholderCount)

        val first = plan.nicknameUpgrades.first { it.contactId == 1L }
        assertEquals("Customer 2", first.currentName)
        assertEquals("Amina Bello", first.whatsAppName)
        assertTrue(first.isGenericPlaceholder)

        val second = plan.nicknameUpgrades.first { it.contactId == 2L }
        assertEquals("IG Tailor", second.currentName)
        assertEquals("Zara Couture Lagos", second.whatsAppName)
        assertTrue(second.isGenericPlaceholder)
        assertTrue(second.isVerifiedBusiness)

        // Ensure "Chinedu Okafor" was NOT downgraded to "Chinedu"
        assertTrue(plan.nicknameUpgrades.none { it.contactId == 3L })
    }

    @Test
    fun `builds business profile enrichments and category group labels without duplicating existing emails`() {
        val locals = listOf(
            localContact(
                id = 10L,
                displayName = "GIG Logistics",
                rawNumbers = "08123456789",
                rawEmails = "hello@giglogistics.com"
            ),
            localContact(
                id = 11L,
                displayName = "Sweet Cravings",
                rawNumbers = "+2348199990000",
                rawEmails = ""
            )
        )

        val waContacts = listOf(
            WhatsAppContact(
                jid = "2348123456789@s.whatsapp.net",
                phoneNumber = "+2348123456789",
                verifiedName = "GIG Logistics Nigeria",
                isBusiness = true,
                businessProfile = BusinessProfile(
                    category = "Transportation & Logistics",
                    email = "HELLO@giglogistics.com", // Already present case-insensitively
                    website = listOf("https://giglogistics.com"),
                    address = "Victoria Island, Lagos",
                    description = "Nationwide express delivery"
                )
            ),
            WhatsAppContact(
                jid = "2348199990000@s.whatsapp.net",
                phoneNumber = "+2348199990000",
                verifiedName = "Sweet Cravings Bakery",
                isBusiness = true,
                businessProfile = BusinessProfile(
                    category = "Food & Beverage",
                    email = "orders@sweetcravings.ng"
                )
            )
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = locals
        )

        assertEquals(2, plan.businessEnrichments.size)
        val gigEnrichment = plan.businessEnrichments.first { it.contactId == 10L }
        assertEquals(null, gigEnrichment.emailToAdd) // Existing email skipped
        assertEquals(listOf("https://giglogistics.com"), gigEnrichment.websitesToAdd)
        assertEquals("Victoria Island, Lagos", gigEnrichment.addressToAdd)
        assertEquals("Transportation & Logistics", gigEnrichment.categoryTitle)

        val bakeryEnrichment = plan.businessEnrichments.first { it.contactId == 11L }
        assertEquals("orders@sweetcravings.ng", bakeryEnrichment.emailToAdd)

        assertEquals(2, plan.categoryLabels.size)
        assertEquals(
            mapOf(
                "WhatsApp • Food & Beverage" to 1,
                "WhatsApp • Transportation & Logistics" to 1
            ),
            plan.categoryCounts
        )
    }

    @Test
    fun `identifies dead secondary numbers while keeping active WhatsApp numbers and ignoring format variants`() {
        val locals = listOf(
            // Contact 20 has 1 active WhatsApp number and 1 confirmed dead secondary number
            localContact(
                id = 20L,
                displayName = "Kemi Adeyemi",
                rawNumbers = "+2348031112222, 08029998888"
            ),
            // Contact 21 has two formatting variants of the exact same active WhatsApp number -> must NOT prune!
            localContact(
                id = 21L,
                displayName = "Seyi Lawal",
                rawNumbers = "08051234567, +2348051234567"
            ),
            // Contact 22 has NO active WhatsApp numbers -> handled by Non-WhatsApp contacts, NOT secondary prune!
            localContact(
                id = 22L,
                displayName = "Old Landline",
                rawNumbers = "08020001111, 08020002222"
            )
        )

        val waContacts = listOf(
            WhatsAppContact(
                jid = "2348031112222@s.whatsapp.net",
                phoneNumber = "+2348031112222",
                pushName = "Kemi"
            ),
            WhatsAppContact(
                jid = "2348051234567@s.whatsapp.net",
                phoneNumber = "+2348051234567",
                pushName = "Seyi"
            )
        )

        val cachedAccuracy = mapOf(
            "2348031112222" to true,
            "2348029998888" to false,
            "2348020001111" to false,
            "2348020002222" to false
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = locals,
            cachedWhatsAppResults = cachedAccuracy
        )

        assertEquals(1, plan.deadSecondaryNumbers.size)
        val candidate = plan.deadSecondaryNumbers.single()
        assertEquals(20L, candidate.contactId)
        assertEquals(listOf("+2348031112222"), candidate.activeWhatsAppNumbers)
        assertEquals(listOf("08029998888"), candidate.inactiveNumbersToRemove)
        assertTrue(candidate.verifiedInactiveByCloudCheck)
    }

    @Test
    fun `redacts PII in model toString outputs`() {
        val candidate = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = listOf(
                WhatsAppContact(
                    jid = "2348031234567@s.whatsapp.net",
                    phoneNumber = "+2348031234567",
                    pushName = "Secret Person"
                )
            ),
            existingPhoneContacts = listOf(
                localContact(99L, "Customer 9", "+2348031234567")
            )
        ).nicknameUpgrades.single()

        val text = candidate.toString()
        assertFalse(text.contains("Secret Person"))
        assertFalse(text.contains("Customer 9"))
        assertFalse(text.contains("2348031234567"))
        assertTrue(text.contains("***REDACTED***"))
    }
}
