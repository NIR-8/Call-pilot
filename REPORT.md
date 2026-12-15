# CallPilot automation report — 2026-12-15

## Completed
- PR #19: the approved full-screen OneVault login is now the first launch screen. Vault ID and password are shown directly on that page; the dashboard and background services start only after successful sign-in or guest entry.
- PR #20: applied the approved blue handset-and-waves CallPilot launcher artwork.
- Android build and CodeQL checks passed.
- Release: [pickup-85](https://github.com/NIR-8/PICKUP/releases/tag/pickup-85).

## Preserved
- Existing CloudLog authentication/session handling and encryption were not changed.
- No signing keys, Firebase keys, or database rules were changed.
- Draft PR #8 (signing-key replacement) remains open and untouched; it needs a separate secure signing-key review before any merge.

## Manual verification
- Install the release APK and confirm the new CallPilot icon.
- Test first-launch Vault sign-in, account creation, guest entry, and returning-user launch on a device.
- Verify call screening and notification permissions on the target Android version.
