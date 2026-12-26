package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.BusinessProfile
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.util.encodeRawContactList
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
                rawEmails = encodeRawContactList(listOf("billing@giglogistics.com", "hello@giglogistics.com"))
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

    @Test
    fun `protects real surnames subset downgrades family labels and secondary number mismatches`() {
        val locals = listOf(
            localContact(1L, "Anita Baker", "+2348010000001"),
            localContact(2L, "Guy Martin", "+2348010000002"),
            localContact(3L, "Doctor Chinedu", "+2348010000003"),
            localContact(4L, "Mom", "+2348010000004"),
            localContact(5L, "Wifey", "+2348010000005"),
            localContact(6L, "Tunde Bakare", "+2348010000006"),
            // Multi-number contact where only secondary number matches another WhatsApp profile
            localContact(7L, "Ada", "+2348010000007\n+2348010000008"),
            // Single-word name with matching prefix on primary number -> SHOULD upgrade
            localContact(8L, "Ada", "+2348010000009")
        )

        val waContacts = listOf(
            WhatsAppContact(jid = "1@s.whatsapp.net", phoneNumber = "+2348010000001", pushName = "Anita"),
            WhatsAppContact(jid = "2@s.whatsapp.net", phoneNumber = "+2348010000002", pushName = "Guy"),
            WhatsAppContact(jid = "3@s.whatsapp.net", phoneNumber = "+2348010000003", pushName = "Chinedu"),
            WhatsAppContact(jid = "4@s.whatsapp.net", phoneNumber = "+2348010000004", pushName = "Grace Adeyemi"),
            WhatsAppContact(
                jid = "5@s.whatsapp.net",
                phoneNumber = "+2348010000005",
                verifiedName = "Grace Catering",
                isBusiness = true
            ),
            WhatsAppContact(
                jid = "6@s.whatsapp.net",
                phoneNumber = "+2348010000006",
                verifiedName = "TB Global Ventures",
                isBusiness = true
            ),
            WhatsAppContact(jid = "8@s.whatsapp.net", phoneNumber = "+2348010000008", pushName = "Ada Okafor"),
            WhatsAppContact(jid = "9@s.whatsapp.net", phoneNumber = "+2348010000009", pushName = "Ada Okafor")
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = locals
        )

        assertEquals(listOf(8L), plan.nicknameUpgrades.map { it.contactId })
        assertEquals("Ada Okafor", plan.nicknameUpgrades.single().whatsAppName)
        assertFalse(plan.nicknameUpgrades.single().isGenericPlaceholder)
    }

    @Test
    fun `supports newline rawNumbers dial pause suffixes and international regional E164 matching`() {
        // 1. Dial-pause conference PIN "+1 (202) 555-0146,8887777" (and legacy ",102#") must NOT split into a fake dead secondary number
        val dialPauseContact = localContact(
            id = 100L,
            displayName = "Conference Bridge",
            rawNumbers = encodeRawContactList(listOf("+1 (202) 555-0146,8887777"))
        ).copy(detectedRegion = "US")

        val legacyPauseContact = localContact(
            id = 107L,
            displayName = "Office Extension",
            rawNumbers = "+1 (202) 555-0146,102#"
        ).copy(detectedRegion = "US")

        // 2. Brazil, China, Spain, Singapore, Russia active WhatsApp numbers saved in local format
        val brazilContact = localContact(
            id = 101L,
            displayName = "Lucas Silva",
            rawNumbers = "11 98765-4321\n11 91111-2222"
        ).copy(detectedRegion = "BR")

        val chinaContact = localContact(
            id = 102L,
            displayName = "Wei Zhang",
            rawNumbers = "138 0013 8000\n+8613800138000"
        ).copy(detectedRegion = "CN")

        val spainContact = localContact(
            id = 103L,
            displayName = "Elena Gomez",
            rawNumbers = "612 345 678\n+34612345678"
        ).copy(detectedRegion = "ES")

        val singaporeContact = localContact(
            id = 104L,
            displayName = "Mei Lin",
            rawNumbers = "8123 4567\n+6581234567"
        ).copy(detectedRegion = "SG")

        val russiaContact = localContact(
            id = 105L,
            displayName = "Ivan Petrov",
            rawNumbers = "8 (916) 123-45-67\n+79161234567"
        ).copy(detectedRegion = "RU")

        // 3. Trunk-0 local number with unknown region must NEVER match +1 NANP WhatsApp number
        val ukTrunkZeroUnknownRegion = localContact(
            id = 106L,
            displayName = "Customer 99",
            rawNumbers = "020 7555 0146"
        ).copy(detectedRegion = null)

        val waContacts = listOf(
            WhatsAppContact(jid = "us@s.whatsapp.net", phoneNumber = "+12025550146", pushName = "Bridge"),
            WhatsAppContact(jid = "br@s.whatsapp.net", phoneNumber = "+5511987654321", pushName = "Lucas"),
            WhatsAppContact(jid = "cn@s.whatsapp.net", phoneNumber = "+8613800138000", pushName = "Wei"),
            WhatsAppContact(jid = "es@s.whatsapp.net", phoneNumber = "+34612345678", pushName = "Elena"),
            WhatsAppContact(jid = "sg@s.whatsapp.net", phoneNumber = "+6581234567", pushName = "Mei"),
            WhatsAppContact(jid = "ru@s.whatsapp.net", phoneNumber = "+79161234567", pushName = "Ivan"),
            WhatsAppContact(jid = "me@s.whatsapp.net", phoneNumber = "+12075550146", pushName = "Maine Shop")
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = listOf(
                dialPauseContact,
                legacyPauseContact,
                brazilContact,
                chinaContact,
                spainContact,
                singaporeContact,
                russiaContact,
                ukTrunkZeroUnknownRegion
            ),
            defaultRegion = "ZZ"
        )

        // Only Brazil contact has a genuinely distinct inactive second number ("11 91111-2222")
        assertEquals(listOf(101L), plan.deadSecondaryNumbers.map { it.contactId })
        assertEquals(listOf("11 98765-4321"), plan.deadSecondaryNumbers.single().activeWhatsAppNumbers)
        assertEquals(listOf("11 91111-2222"), plan.deadSecondaryNumbers.single().inactiveNumbersToRemove)
        // Trunk-0 number did NOT match +12075550146
        assertTrue(plan.nicknameUpgrades.none { it.contactId == 106L })
    }

    @Test
    fun `excludes ignoredContactIds and sensitive contacts across all four Cloud Suite tools`() {
        val ignoredBiz = localContact(
            id = 201L,
            displayName = "Customer 1",
            rawNumbers = "+2348031112222\n08029998888"
        )
        val sensitiveBiz = localContact(
            id = 202L,
            displayName = "Customer 2",
            rawNumbers = "+2348033334444\n08027776666",
            isSensitive = true
        )
        val waContacts = listOf(
            WhatsAppContact(
                jid = "2348031112222@s.whatsapp.net",
                phoneNumber = "+2348031112222",
                verifiedName = "Safe List Ventures",
                isBusiness = true,
                businessProfile = BusinessProfile(category = "Finance", email = "info@safelist.ng")
            ),
            WhatsAppContact(
                jid = "2348033334444@s.whatsapp.net",
                phoneNumber = "+2348033334444",
                verifiedName = "Sensitive Ventures",
                isBusiness = true,
                businessProfile = BusinessProfile(category = "Finance", email = "info@sensitive.ng")
            )
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = listOf(ignoredBiz, sensitiveBiz),
            ignoredContactIds = setOf(201L)
        )

        assertTrue(plan.nicknameUpgrades.isEmpty())
        assertTrue(plan.businessEnrichments.isEmpty())
        assertTrue(plan.categoryLabels.isEmpty())
        assertTrue(plan.deadSecondaryNumbers.isEmpty())
    }

    @Test
    fun `falls back to defaultRegion when foreign secondary format issue sets detectedRegion`() {
        // US device user whose primary number is local US ("202-555-0146") and secondary missing-'+'
        // UK number ("447700900123") set detectedRegion = "GB"
        val usPrimaryWithUkSecondary = localContact(
            id = 301L,
            displayName = "Client 7",
            rawNumbers = encodeRawContactList(listOf("202-555-0146", "447700900123"))
        ).copy(isFormatIssue = true, detectedRegion = "GB")

        // UK device user whose primary number is local UK trunk-0 ("020 7946 0958") and secondary
        // missing-'+' US number ("12025550199") set detectedRegion = "US"
        val ukPrimaryWithUsSecondary = localContact(
            id = 302L,
            displayName = "Vendor 4",
            rawNumbers = encodeRawContactList(listOf("020 7946 0958", "12025550199"))
        ).copy(isFormatIssue = true, detectedRegion = "US")

        val usPlan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = listOf(
                WhatsAppContact(
                    jid = "12025550146@s.whatsapp.net",
                    phoneNumber = "+12025550146",
                    pushName = "Jordan Carter"
                )
            ),
            existingPhoneContacts = listOf(usPrimaryWithUkSecondary),
            cachedWhatsAppResults = mapOf(
                "12025550146" to true,
                "447700900123" to false
            ),
            defaultRegion = "US"
        )

        assertEquals(1, usPlan.nicknameUpgrades.size)
        assertEquals("Jordan Carter", usPlan.nicknameUpgrades.single().whatsAppName)
        assertEquals(1, usPlan.deadSecondaryNumbers.size)
        assertEquals(listOf("202-555-0146"), usPlan.deadSecondaryNumbers.single().activeWhatsAppNumbers)
        assertEquals(listOf("447700900123"), usPlan.deadSecondaryNumbers.single().inactiveNumbersToRemove)
        assertTrue(usPlan.deadSecondaryNumbers.single().verifiedInactiveByCloudCheck)

        val ukPlan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = listOf(
                WhatsAppContact(
                    jid = "442079460958@s.whatsapp.net",
                    phoneNumber = "+442079460958",
                    pushName = "Oliver Smith"
                )
            ),
            existingPhoneContacts = listOf(ukPrimaryWithUsSecondary),
            cachedWhatsAppResults = mapOf(
                "442079460958" to true,
                "12025550199" to false
            ),
            defaultRegion = "GB"
        )

        assertEquals(1, ukPlan.nicknameUpgrades.size)
        assertEquals("Oliver Smith", ukPlan.nicknameUpgrades.single().whatsAppName)
        assertEquals(1, ukPlan.deadSecondaryNumbers.size)
        assertEquals(listOf("020 7946 0958"), ukPlan.deadSecondaryNumbers.single().activeWhatsAppNumbers)
        assertEquals(listOf("12025550199"), ukPlan.deadSecondaryNumbers.single().inactiveNumbersToRemove)
    }

    @Test
    fun `honors verified negative USync cache results over historical WhatsApp contacts entries`() {
        val multiLineContact = localContact(
            id = 401L,
            displayName = "Chinedu Okeke",
            rawNumbers = encodeRawContactList(listOf("+2348031112222", "08029998888"))
        ).copy(detectedRegion = "NG")

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = listOf(
                WhatsAppContact(
                    jid = "2348031112222@s.whatsapp.net",
                    phoneNumber = "+2348031112222",
                    pushName = "Chinedu"
                ),
                // Stale historical chat entry still present in Baileys /contacts
                WhatsAppContact(
                    jid = "2348029998888@s.whatsapp.net",
                    phoneNumber = "+2348029998888",
                    pushName = "Chinedu Old Line"
                )
            ),
            existingPhoneContacts = listOf(multiLineContact),
            cachedWhatsAppResults = mapOf(
                "2348031112222" to true,
                // Verified deactivated by fresh USync accuracy check
                "2348029998888" to false
            ),
            defaultRegion = "NG"
        )

        assertEquals(1, plan.deadSecondaryNumbers.size)
        val candidate = plan.deadSecondaryNumbers.single()
        assertEquals(401L, candidate.contactId)
        assertEquals(listOf("+2348031112222"), candidate.activeWhatsAppNumbers)
        assertEquals(listOf("08029998888"), candidate.inactiveNumbersToRemove)
        assertTrue(candidate.verifiedInactiveByCloudCheck)
    }
}
