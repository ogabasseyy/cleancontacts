# CleanContacts AI (Contacts Cleaner)

**CleanContacts AI** is a privacy-first Kotlin Multiplatform (Android & iOS) contact intelligence and address-book cleanup app built with **Compose Multiplatform**, **Room KMP**, **Koin**, and **Clean Architecture**. It scans 50,000+ contacts smoothly on-device and unlocks an optional **WhatsApp Cloud Suite** for contact name recovery, business profile enrichment, smart category labeling, and dead number cleanup.

📖 **Full Feature Catalog:** See [**`docs/features/README.md`**](./docs/features/README.md) and [**`docs/features/whatsapp-cloud-suite.md`**](./docs/features/whatsapp-cloud-suite.md) (also accessible in-app via **Settings → Features Directory**).

---

## Key Features

### WhatsApp Cloud Suite (Optional Cloud Link)
- **Save Unsaved Chats & `+234...` Numbers** — Recover real WhatsApp profile (`pushName`) and verified business (`verifiedName`) names for unsaved chats and phone-only entries, with `.vcf` / `.csv` preview.
- **Replace Generic Nicknames with Official Names** — Review and upgrade placeholders like `"Customer 2"`, `"IG Tailor"`, or `"Dispatch"` to official WhatsApp names with 1-tap Undo.
- **WhatsApp Business Profile Enrichment** — Auto-populate missing Company, Category, Business Email, Website URLs, Street Address, and Bio without overwriting existing user fields.
- **Smart Business Category Labels** — Auto-create and assign searchable Google / Device Contact Groups (`WhatsApp • Shopping & Retail`, `WhatsApp • Logistics`, `WhatsApp • Food & Beverage`).
- **Dead Secondary Number Cleanup** — Cross-check multi-number contacts against active WhatsApp numbers to prune dead old lines while keeping active WhatsApp numbers intact.
- **Improve WhatsApp Accuracy & Non-WhatsApp Cleanup** — Verify unformatted local numbers against WhatsApp and safely stage inactive non-WhatsApp contacts in Trash while protecting email-only contacts, shortcodes, and Safe List items.

### Core On-Device Cleanup & Safety
- **12-Category Junk Detection** — Missing names/numbers, repetitive digits, symbol-only, numerical names, emoji-only, fancy Unicode fonts, invalid characters, and suspicious numbers.
- **Smart Duplicate & Cross-Account Consolidation** — Exact number, email, name, and fuzzy typo matching across Google, iCloud, and local device accounts.
- **One-Tap E.164 Format Standardization** — Automatically add missing `+` country prefixes based on SIM/device region.
- **Sensitive ID Shield, Safe List & Reversible Undo History** — Protects PINs/BVNs/SSNs stored in contacts and backs up every cleanup, name upgrade, and number prune for 1-tap Undo.

---

## Repository Structure

```text
CleanContactsAI/
├── androidApp/          # Android application module & ContactsContract provider integration
├── composeApp/          # Shared Compose Multiplatform UI, ViewModels, Navigation & Guest Workspace
├── shared/              # Shared KMP Domain, Detectors, Planners, Room KMP DB, Ktor API & iOS CNContactStore
├── iosApp/              # iOS Xcode host project
├── landing-page/        # Marketing site, documentation, blog & SEO/LLMs endpoints (React 19 + Vite)
└── docs/
    └── features/        # App Features Directory & WhatsApp Cloud Suite specifications
```

---

## Development & Verification

```bash
# Run shared KMP unit tests (detectors, matchers, WhatsApp Cloud Suite planners)
./gradlew :shared:testAndroidHostTest --console=plain

# Run Compose Multiplatform reversible cleanup & safety tests
./gradlew :composeApp:testAndroidHostTest --console=plain

# Assemble Android debug APK
./gradlew :androidApp:assembleDebug --console=plain

# Build & test landing page
cd landing-page && npm test && npm run typecheck && npm run build
```
