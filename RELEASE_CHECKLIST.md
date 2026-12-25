# 🚀 App Store & Beta Release Checklist (CleanContacts AI)

This document outlines the verification gates required for shipping **CleanContacts AI** to Google Play (`beta` / Open Testing first, then `production`) and Apple TestFlight / App Store Connect.

## 0. Beta Channel Gate (Current Default)
- [x] **Root `VERSION` Format**: Keep `VERSION` strictly numeric `major.minor.patch` (e.g., `1.4.0`) so `./scripts/sync-version.sh` and iOS `CFBundleShortVersionString` remain valid.
- [x] **Android Beta Channel**: `androidApp/build.gradle.kts` defaults `releaseChannel` to `"beta"` (`versionName = "1.4.0-beta"`, `BuildConfig.IS_BETA = true`).
- [x] **Google Play CI Track**: `.github/workflows/deploy-android.yml` publishes pushes to `main` and default manual runs to the Google Play **`beta`** track (`-PreleaseChannel=beta`).
- [ ] **Promoting to Production**: Only after Beta sign-off, run **Deploy to Google Play** via `workflow_dispatch` with `track: production` (which sets `-PreleaseChannel=production` and strips `-beta` from `versionName`).

## 1. Google Play Console Setup (Android)
- [x] **Privacy Policy**: Public privacy policy URL configured in-app and in store listing:
  - *URL*: `https://contactscleaner.tech/privacy`
- [ ] **Data Safety Section**:
  - Disclose that you access **Contacts** (Personal Information).
  - Verify collection, sharing, and processing disclosures against the shipped app and privacy policy, including optional user-initiated WhatsApp Cloud Suite linking (`api.contactscleaner.tech`).

## 2. RevenueCat (In-App Purchases)
- [ ] **Production API Key Injection**:
  - Configure `REVENUECAT_API_KEY` in GitHub Actions Secrets (Android) and Xcode Cloud / `local.properties` (iOS & local release builds).
  - `shared/build.gradle.kts` injects `REVENUECAT_API_KEY` into `Secrets.kt` at compile time, and `androidApp/build.gradle.kts` exposes `BuildConfig.REVENUECAT_API_KEY`.
- [ ] **Verify Entitlements & Free Trial Gate**:
  - Ensure the entitlement identifier in RevenueCat matches `"premium"` (`RevenueCatBillingRepository.kt`).
  - Confirm non-Pro users receive `3` free cleanup/Cloud Suite actions before the Paywall appears.

## 3. Technical & Neon Aegis Pre-Ship Checks
- [x] **App Package ID**: `com.ogabassey.contactscleaner` (`androidApp/build.gradle.kts`).
- [x] **R8 Full-Mode Hardening**: `androidApp/proguard-rules.pro` preserves Room KMP (`RoomDatabaseConstructor`), `ContactSyncWorker`, `@Serializable` routes/DTOs (`INSTANCE` & `Companion`), and domain enums.
- [ ] **Release Bundle Verification**:
  - Run `./gradlew :androidApp:bundleRelease` and `./scripts/verify-android-release-quality.sh`.
  - Run `./scripts/sync-version.sh` to verify iOS `MARKETING_VERSION` sync.
- [ ] **Feature Smoke Pass (Beta)**:
  - Junk Cleanup, Duplicate Link/Group, Cross-Account Consolidation, Format Standardization, Sensitive Data Shield + Safe List, History/Trash Undo & Permanent Purge, and WhatsApp Cloud Suite (`Fast Verify` + `Full Audit` + 4 Cloud tools).

## 4. Marketing & Stores
- [ ] **Screenshots**: Capture 5-8 screenshots covering Dashboard, Deep Scan, Results, WhatsApp Cloud Suite, and History/Trash safety review.
- [ ] **Release Notes**: Highlight reversible Cleaner Trash, Sensitive ID Shield, and the Beta WhatsApp Cloud Suite.
