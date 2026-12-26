# WhatsApp Cloud Suite Architecture

The **WhatsApp Cloud Suite** separates instant, zero-network local **Social Connections** (native `com.whatsapp` / `com.whatsapp.w4b` / Telegram raw-contact detection on Android) from opt-in, cloud-unlocked intelligence powered by a user's linked WhatsApp companion session.

## Architecture Overview

```mermaid
flowchart LR
    UI["Compose Multiplatform UI\nResultsScreen / WhatsAppContactsScreen"] --> VM["WhatsAppContactsViewModel\n& WhatsAppLinkViewModel"]
    VM --> NSP["WhatsAppNameSyncPlanner\n(Unsaved & +234... Contacts)"]
    VM --> CSP["WhatsAppCloudSuitePlanner\n(Nicknames, Business Enrich,\nSmart Labels, Dead Numbers)"]
    VM --> Repo["ContactRepository\n(Android ContactsContract / iOS CNContactStore)"]
    VM --> Api["WhatsAppDetectorRepository\n(Ktor REST + WebSocket)"]
    Repo --> Undo["BackupRepository & UndoUseCase\n(1-Tap Undo Snapshots)"]
```

## Core Planners (`shared/src/commonMain`)

1. **`WhatsAppNameSyncPlanner`**:
   - Matches synced `WhatsAppContact` records against editable `LocalContact` rows in $O(1)$ using full E.164 digits and 8/9/10-digit national subscriber suffixes (`0803...` ↔ `+234803...`).
   - Inserts brand-new unsaved WhatsApp numbers into the user's primary syncable account (e.g. dominant Google account) and renames existing phone-number-only contacts (`+234...`) in place.

2. **`WhatsAppCloudSuitePlanner`**:
   - **Nickname / Placeholder Upgrades (`NicknameUpgradeCandidate`)**:
     - Detects commerce/service role tokens (`customer`, `vendor`, `dispatch`, `rider`, `tailor`, `plumber`, `ig`, `whatsapp`, etc.) and trailing numeric suffixes (`Customer 2`, `Chidi (1)`).
     - Protects richer saved full names so `"Chinedu Okafor"` is never downgraded to a shorter `"Chinedu"` pushName.
   - **Business Profile Enrichment (`ContactBusinessEnrichment`)**:
     - Extracts `verifiedName`, `category`, `email`, `website`, `address`, and `description` from `WhatsAppContact.businessProfile`.
     - Strictly additive: platform writers inspect existing `Organization`, `Email`, `Website`, `StructuredPostal`, and `Note` rows before inserting so user-authored fields are never overwritten or duplicated.
   - **Smart Business Category Labels (`BusinessCategoryLabelAssignment`)**:
     - Maps verified business categories to clean group titles (`WhatsApp • <Category>`).
     - Creates/reuses `ContactsContract.Groups` (`GROUP_VISIBLE = 1`) on Android and `CNGroup` on iOS, then assigns `GroupMembership` / `CNSaveRequest.addMember`.
   - **Dead Secondary Number Cleanup (`DeadSecondaryNumberCandidate`)**:
     - Inspects multi-number contacts (`2+` dialable numbers) that have at least one confirmed active WhatsApp number and at least one inactive secondary number.
     - Ignores national/international formatting variants of the same subscriber number on the same card (`0805...` + `+234805...`), skips shortcodes and USSD strings, never leaves a contact with zero phone numbers, and pre-selects only numbers explicitly verified inactive (`hasWhatsApp == false`) by **Improve Accuracy**.

## Security & PII Protection

- All domain and API data classes (`WhatsAppContact`, `BusinessProfile`, `LocalContact`, `Contact`, `NicknameUpgradeCandidate`, `ContactBusinessEnrichment`, `BusinessCategoryLabelAssignment`, `DeadSecondaryNumberCandidate`, `Snapshot`) override `toString()` with `***REDACTED***` to prevent accidental PII leakage into logs (CWE-532).
- Read-only synced raw contacts (`com.whatsapp`, `com.whatsapp.w4b`, `org.telegram.messenger`) and `isSensitive` records are excluded from destructive or overwrite planners.

## Fast Verify (Cloud-on-Local Delta Mode) vs. Full Audit

- **Fast Verify (`AccuracyCheckMode.FAST_DELTA`, ~5–10× faster on Android):**
  - Uses local `ContactsContract` (`com.whatsapp` / `com.whatsapp.w4b`) as the instant offline baseline and sends live `/check` batches **only** for contacts marked `Non-WhatsApp`, contacts with `isFormatIssue`, and multi-number contacts (`rawNumbers` containing `,`), skipping numbers already verified in `whatsapp_cache`.
  - Non-destructively merges results via `mergeCacheWithAccuracyResults(...)` so previously synced WhatsApp Business metadata stays intact, and persists incremental 3,000-number checkpoints so interrupted runs resume seamlessly.
- **Full Audit (`AccuracyCheckMode.FULL_AUDIT`):**
  - Re-verifies every unique phone number in the address book against WhatsApp's live directory to catch both false Non-WhatsApp contacts and stale/deactivated old WhatsApp accounts.

