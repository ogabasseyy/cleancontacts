# Contacts Cleaner 1.4.0 review

## App access instructions for the 1.4.0 candidate

Use these steps only with the 22-card guest workspace. Build 1225 has the earlier six-card workspace.

No Contacts Cleaner login is needed. On a fresh install choose “Continue as guest”.
On a returning installation open About (the info icon) → Guest workspace.
The “Demo • Fictional contacts” banner marks the isolated session. Tap the dashboard
scan button, then Duplicates → Duplicate Numbers → Ada’s group. Choose LINK on
Android or GROUP on iOS. Return to Scan Results → History and tap Undo.
For cross-account cleanup, open Duplicates → Cross-Account. Open Ada,
keep work@example.com, and choose CONSOLIDATE. The other copy moves to
History & Trash. Undo restores both copies. Select All lets you try both
matches at once; keep Personal and undo the batch from History.
Try Missing Numbers to move a sample card to Trash and undo it from History.
Social Connections shows simulated WhatsApp results. On Android, tap Simulate check,
then WhatsApp and the pencil next to Sam Taylor to edit the fictional name.
The guest dashboard info icon → Purchases previews purchase and restore with
no store transaction. Exit demo and open it again
to reset all sample data. No cleanup quota applies in demo mode.
Guest mode requires no permission, purchase, pairing code or third-party account.
It does not grant a paid entitlement or connect to a real WhatsApp account.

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
  pairing and paid functionality, in Play Console only. The guest workspace is a simulation
  and does not authenticate a live account. Never put credentials in this repo.
- Check the Data safety declaration against the optional cloud features.
  Uploading leaves the release pending manual review submission.

[Google Play app access guidance](https://support.google.com/googleplay/android-developer/answer/15748846)
and [edits.commit](https://developers.google.com/android-publisher/api-ref/rest/v3/edits/commit).

## Feedback API release verification

The VPS workflow only copies static files. The app uses
`https://contactscleaner.tech/api/feedback`, served by Vercel at the time
of this review. Git builds are skipped in `landing-page/vercel.json`.
Before considering the feedback fix live, have the deployment owner verify
the production alias and deploy the reviewed revision to the existing
`contacts_cleaner` project (root directory `landing-page`). This also
updates the public website. Verify the deployment commit and confirm
that an OPTIONS request with the website Origin returns that exact origin
instead of a wildcard. Test the five-request limit on staging with mocked
mail delivery. The in-memory limit is per instance. Use an edge rule for
a cross-instance limit if required.
