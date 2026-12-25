package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.BusinessProfile
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.model.AccountGroupSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class WhatsAppNameSyncPlannerTest {

    private fun localContact(
        id: Long,
        displayName: String?,
        rawNumbers: String,
        normalizedNumber: String? = null,
        accountType: String? = "com.google",
        accountName: String? = "basseybjjohn@gmail.com"
    ) = LocalContact(
        id = id,
        displayName = displayName,
        normalizedNumber = normalizedNumber,
        rawNumbers = rawNumbers,
        rawEmails = "",
        isWhatsApp = true,
        isTelegram = false,
        accountType = accountType,
        accountName = accountName,
        isJunk = false,
        junkType = null,
        duplicateType = null,
        isFormatIssue = false,
        detectedRegion = "NG",
        lastSynced = 1_000L
    )

    @Test
    fun `plan inserts unsaved numbers, renames phone-number-only contacts, and keeps named contacts untouched`() {
        val existing = listOf(
            // Saved only as raw number -> should be renamed
            localContact(
                id = 10L,
                displayName = "+234 905 839 5445",
                rawNumbers = "+2349058395445",
                normalizedNumber = "+2349058395445"
            ),
            // Saved in local Nigerian 080 format with blank name -> should match +2348030581075 and be renamed
            localContact(
                id = 11L,
                displayName = "",
                rawNumbers = "0803 058 1075",
                normalizedNumber = null
            ),
            // Already has a real name -> should NOT be overwritten
            localContact(
                id = 12L,
                displayName = "Oba David",
                rawNumbers = "+2347045045566",
                normalizedNumber = "+2347045045566"
            ),
            // Read-only WhatsApp raw contact -> should not prevent inserting into editable Google account
            localContact(
                id = 99L,
                displayName = "+2348120001111",
                rawNumbers = "+2348120001111",
                normalizedNumber = "+2348120001111",
                accountType = "com.whatsapp.w4b",
                accountName = "WhatsApp Business"
            )
        )

        val whatsAppContacts = listOf(
            // Matches id=10 (saved as +234...), name is phone-like, pushName has real WhatsApp name
            WhatsAppContact(
                jid = "2349058395445@s.whatsapp.net",
                phoneNumber = "+2349058395445",
                name = "+234 905 839 5445",
                pushName = "Chinedu Gadgets"
            ),
            // Matches id=11 via national format 08030581075, business verifiedName present
            WhatsAppContact(
                jid = "2348030581075@s.whatsapp.net",
                phoneNumber = "+2348030581075",
                name = null,
                pushName = null,
                verifiedName = "Amina Logistics",
                isBusiness = true
            ),
            // Matches id=12 which already has a real name -> skip
            WhatsAppContact(
                jid = "2347045045566@s.whatsapp.net",
                phoneNumber = "+2347045045566",
                pushName = "David O."
            ),
            // Unsaved in Google Contacts (only existed in com.whatsapp.w4b) -> insert new Google contact
            WhatsAppContact(
                jid = "2348120001111@s.whatsapp.net",
                phoneNumber = "+2348120001111",
                pushName = "Tunde Repairs",
                isBusiness = true,
                businessProfile = BusinessProfile(email = "tunde@example.com")
            ),
            // Unsaved but has no WhatsApp profile/business name -> skip
            WhatsAppContact(
                jid = "2348099998888@s.whatsapp.net",
                phoneNumber = "+2348099998888",
                name = "+2348099998888",
                pushName = "~"
            )
        )

        val accountGroups = listOf(
            AccountGroupSummary(accountName = "WhatsApp Business", accountType = "com.whatsapp.w4b", count = 5000),
            AccountGroupSummary(accountName = "basseybjjohn@gmail.com", accountType = "com.google", count = 4000)
        )

        val plan = WhatsAppNameSyncPlanner.plan(
            whatsAppContacts = whatsAppContacts,
            existingPhoneContacts = existing,
            accountGroups = accountGroups
        )

        assertEquals("com.google", plan.targetAccount.accountType)
        assertEquals("basseybjjohn@gmail.com", plan.targetAccount.accountName)
        assertEquals(1, plan.alreadyNamedCount)
        assertEquals(1, plan.missingWhatsAppNameCount)

        // 1 brand-new contact (+2348120001111 -> Tunde Repairs)
        assertEquals(1, plan.newContactsToSave.size)
        val newContact = plan.newContactsToSave.single()
        assertEquals("Tunde Repairs", newContact.name)
        assertEquals(listOf("+2348120001111"), newContact.numbers)
        assertEquals(listOf("tunde@example.com"), newContact.emails)
        assertEquals("com.google", newContact.accountType)
        assertEquals("basseybjjohn@gmail.com", newContact.accountName)

        // 2 number-only/blank contacts renamed (10L -> Chinedu Gadgets, 11L -> Amina Logistics)
        assertEquals(
            mapOf(
                10L to "Chinedu Gadgets",
                11L to "Amina Logistics"
            ),
            plan.existingContactsToRename
        )
        assertEquals(3, plan.previewContacts.size)
    }

    @Test
    fun `WhatsAppContact toString redacts verifiedName and preferredWhatsAppName prioritizes verified business name`() {
        val businessContact = WhatsAppContact(
            jid = "2348012345678@s.whatsapp.net",
            phoneNumber = "+2348012345678",
            name = "+234 801 234 5678",
            pushName = "Kemi Fashion",
            verifiedName = "Kemi Couture Ltd",
            isBusiness = true
        )

        assertEquals("Kemi Couture Ltd", businessContact.preferredWhatsAppName)
        assertEquals("Kemi Couture Ltd", businessContact.effectiveDisplayName)

        val personalOrUnverifiedContact = businessContact.copy(
            verifiedName = ".",
            isBusiness = false
        )
        assertEquals("Kemi Fashion", personalOrUnverifiedContact.preferredWhatsAppName)

        val redacted = businessContact.toString()
        assertFalse(redacted.contains("Kemi Fashion"))
        assertFalse(redacted.contains("Kemi Couture Ltd"))
        assertFalse(redacted.contains("+2348012345678"))
        assertTrue(redacted.contains("verifiedName=***REDACTED***"))
    }

    @Test
    fun `plan skips ignored and sensitive contacts without duplicating them and redacts plan PII`() {
        val ignoredPhoneOnly = localContact(
            id = 50L,
            displayName = "+2348011112222",
            rawNumbers = "+2348011112222"
        )
        val sensitivePhoneOnly = localContact(
            id = 51L,
            displayName = "+2348033334444",
            rawNumbers = "+2348033334444"
        ).copy(isSensitive = true)
        val brazilPhoneOnly = localContact(
            id = 52L,
            displayName = "",
            rawNumbers = "11 98765-4321"
        ).copy(detectedRegion = null)
        val trunkZeroUnknown = localContact(
            id = 53L,
            displayName = "",
            rawNumbers = "020 7555 0146"
        ).copy(detectedRegion = null)

        val waContacts = listOf(
            WhatsAppContact(jid = "1@s.whatsapp.net", phoneNumber = "+2348011112222", pushName = "Ignored Name"),
            WhatsAppContact(jid = "2@s.whatsapp.net", phoneNumber = "+2348033334444", pushName = "Sensitive Name"),
            WhatsAppContact(jid = "3@s.whatsapp.net", phoneNumber = "+5511987654321", pushName = "Mateus Rocha"),
            WhatsAppContact(jid = "4@s.whatsapp.net", phoneNumber = "+12075550146", pushName = "Maine Store")
        )

        val plan = WhatsAppNameSyncPlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = listOf(ignoredPhoneOnly, sensitivePhoneOnly, brazilPhoneOnly, trunkZeroUnknown),
            ignoredContactIds = setOf(50L),
            defaultRegion = "BR"
        )

        // Ignored (50L) and sensitive (51L) are neither renamed nor duplicated as new contacts;
        // Brazil contact (52L) matches via defaultRegion="BR"; +12075550146 does NOT match trunk-0 53L so it is inserted as new.
        assertEquals(mapOf(52L to "Mateus Rocha"), plan.existingContactsToRename)
        assertEquals(listOf("Maine Store"), plan.newContactsToSave.map { it.name })

        val planText = plan.toString()
        assertFalse(planText.contains("basseybjjohn@gmail.com"))
        assertFalse(planText.contains("Mateus Rocha"))
        assertFalse(planText.contains("Maine Store"))
        assertTrue(planText.contains("***REDACTED***"))
    }
}
