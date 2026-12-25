# CleanContacts AI — App Features Directory

This directory documents the complete capability catalog of **CleanContacts AI** (`com.ogabassey.contactscleaner`) across Android and iOS, matching the in-app **Features Directory** (`FeaturesDirectoryScreen`).

---

## 1. WhatsApp Cloud Suite (Cloud-Unlocked)

Unlocked when a user optionally links their WhatsApp or WhatsApp Business account via an 8-digit companion pairing code (`WhatsAppLinkScreen`). Zero local phonebook contacts are uploaded during sync; the linked companion session streams WhatsApp's own contact metadata directly to the user's isolated session.

| Feature | Summary | Undo / Safety |
| :--- | :--- | :--- |
| **Save Unsaved Chats & `+234...` Numbers** | Recovers real WhatsApp profile (`pushName`) and verified business (`verifiedName`) names for unsaved chat participants and contacts saved only as raw phone numbers. Includes `.vcf` / `.csv` preview before writing. | Existing named contacts are never touched; number-only updates record a `WHATSAPP_NAME_SYNC` snapshot. |
| **Replace Generic Nicknames with Official WhatsApp Names** | Detects placeholder & role names (`"Customer 2"`, `"IG Tailor"`, `"Dispatch"`, `"Vendor"`) and offers a side-by-side diff review to upgrade them to official WhatsApp names while protecting richer saved full names (`"Chinedu Okafor"` is never downgraded to `"Chinedu"`). | 1-tap Undo in **History & Trash** (`WHATSAPP_NAME_SYNC`). |
| **WhatsApp Business Profile Enrichment** | Populates missing **Company / Organization**, **Category / Job Title**, **Business Email**, **Website URLs**, **Street Address**, and **Description Note** on existing device or Google contacts from verified WhatsApp Business metadata. | Non-destructive: only fills empty/missing fields and never overwrites existing user fields (`BUSINESS_ENRICH`). |
| **Smart Business Category Labels** | Automatically creates and assigns native Google / Device Contact Groups (`ContactsContract.Groups` on Android, `CNGroup` on iOS) such as `WhatsApp • Shopping & Retail`, `WhatsApp • Transportation & Logistics`, and `WhatsApp • Food & Beverage`. | Idempotent group membership (`BUSINESS_LABELS`). |
| **Dead Secondary Number Cleanup** | Cross-checks multi-number contacts against active WhatsApp numbers so users can prune dead/inactive secondary lines while keeping active WhatsApp numbers intact. Only numbers explicitly confirmed non-WhatsApp by **Improve Accuracy** are pre-selected by default. | Enforces `>= 1` remaining phone number invariant + 1-tap Undo (`PRUNE_NUMBERS`). |
| **Improve WhatsApp Accuracy** | Verifies local and unformatted phone numbers directly against WhatsApp in batches with live progress indicators, eliminating false non-WhatsApp classifications caused by missing `+` country codes. | Updates local Room cache flags without modifying phonebook records. |
| **Non-WhatsApp Contact Cleanup** | Identifies phone contacts not registered on WhatsApp and stages them into reversible Trash. Automatically excludes email/Telegram-only contacts (`NO_NUMBER`), carrier/bank shortcodes (`SHORT_NUMBER`), USSD codes (`*`/`#`), sensitive IDs, and Safe List contacts. | Reversible staging in **History & Trash** (`TRASH`) before permanent deletion. |
| **vCard (`.vcf`) & CSV Export** | Exports All, Business-only, Personal-only, or Unsaved/Unnamed preview lists to standard `.vcf` (vCard 3.0 with `X-WHATSAPP-BUSINESS`, `ORG`, `EMAIL`, `URL`, `ADR`, `NOTE`) and `.csv`. | Read-only export via native OS share sheet. |

See [whatsapp-cloud-suite.md](./whatsapp-cloud-suite.md) for deep architectural and data-flow details.

---

## 2. Core Cleanup & Deduplication (100% On-Device)

All core scanning, classification, and formatting runs locally on-device using Kotlin Multiplatform (`shared`) and Room KMP, handling 50,000+ contacts smoothly off the main UI thread.

- **12-Category Junk Contact Detection** (`JunkDetector`):
  - Missing Names (`NO_NAME`)
  - Missing Numbers (`NO_NUMBER`)
  - Suspicious / Test Numbers (`SUSPICIOUS_NUMBER`)
  - Repetitive Digits (`REPETITIVE_DIGITS`)
  - Invalid Characters (`INVALID_CHAR`)
  - Overly Long Numbers (`LONG_NUMBER`)
  - Shortcodes (`SHORT_NUMBER`)
  - Symbol-Only Names (`SYMBOL_NAME`)
  - Numerical-Only Names (`NUMERICAL_NAME`)
  - Emoji-Only Names (`EMOJI_NAME`)
  - Stylized / Fancy Unicode Fonts (`FANCY_FONT_NAME`)
  - Overly Long Names (`LONG_NAME`)
- **Duplicate & Cross-Account Consolidation** (`DuplicateDetector`):
  - Exact Phone Number Duplicates (`DUP_NUMBER`)
  - Exact Email Duplicates (`DUP_EMAIL`)
  - Exact Name Duplicates (`DUP_NAME`)
  - Fuzzy / Similar Name Duplicates (`DUP_SIMILAR_NAME`, e.g., `Robin Parker` vs `Robyn Parker`)
  - Cross-Account Duplicates (`DUP_CROSS_ACCOUNT`) — Consolidate duplicate cards spread across Google, iCloud, and local device storage into one chosen primary account.
- **One-Tap E.164 International Format Standardization** (`FormatDetector`):
  - Detects local numbers missing international `+` country dialing prefixes using device SIM/locale region inference and normalizes them to E.164 (`+234...`, `+1...`, `+44...`).

---

## 3. Privacy, PII Shield & Reversible Safety

- **Sensitive ID & Banking PII Shield** (`SensitiveDataDetector`):
  - Automatically flags contacts storing PINs, SSNs, BVNs, NINs, or bank/account numbers so users can move them to the **Safe List** instead of accidentally deleting them during bulk junk or non-WhatsApp cleanup.
- **Safe List (`IgnoredContactDao`)**:
  - Contacts added to the Safe List are permanently excluded from Junk, Non-WhatsApp, and automated cleanup batches until removed from the Safe List.
- **Reversible Trash & 1-Tap Undo History (`BackupRepository` & `UndoUseCase`)**:
  - Destructive deletions stage contacts in **Trash** first (`TRASH`) rather than immediately wiping device/cloud records, and in-place mutations (`LINK`, `GROUP`, `CONSOLIDATE`, `WHATSAPP_NAME_SYNC`, `PRUNE_NUMBERS`) store full pre-mutation snapshots for 1-tap restoration.
- **Interactive Guest Workspace (`GuestRepository`)**:
  - Zero-permission sandboxed demo environment populated with fictional contacts so users can test scanning, merging, formatting, WhatsApp accuracy simulation, and Undo before granting Contacts permission.
