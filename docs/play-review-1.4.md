# Contacts Cleaner 1.4.0 review

## App access instructions for the 1.4.0 candidate

No Contacts Cleaner login is needed. On a fresh install tap “Try a sample merge”.
Tap “Merge sample contacts”, then “Undo sample merge”. Scroll to “See sample
results” to explore WhatsApp contacts using the All, Business and Personal
filters. Close the sample and return to the dashboard. These examples use
fictional records and do not require a phone number or contact permissions.

To scan device contacts, tap “Scan my contacts” and grant contacts access.
Use a test device with sample contacts. WhatsApp cloud checking is optional.
On Link WhatsApp tap “Continue without WhatsApp” to return to results.
Open the dashboard info button and choose Purchases to find Restore Purchases.

## Before sending for review

- Verify these steps against the signed candidate, including a denied permission
  and a returning subscriber. Test upgrades from production build 1207.
- In Play Console confirm the new bundle replaces rejected 1.3.0 changes.
  Do not submit the old pending rollout.
- Provide reusable access for any restricted live features, including third-party
  pairing and paid functionality, in Play Console only. The sample is a preview
  and does not authenticate a live account. Never put credentials in this repo.
- Check the Data safety declaration against the optional cloud features.
  Uploading leaves the release pending manual review submission.

[Google Play app access guidance](https://support.google.com/googleplay/android-developer/answer/15748846)
and [edits.commit](https://developers.google.com/android-publisher/api-ref/rest/v3/edits/commit).
