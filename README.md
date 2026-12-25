# CallPilot

**Every Call. Smarter Handling.**

Your calls, your people, your control.


Android call-screening and voice call assistant.

## Build
- Android Studio: open this repository as an Android project and build the `app` debug variant.
- GitHub Actions: push to `main` or run **Build CallPilot APK** manually. The workflow builds the APK, uploads it as an artifact, and publishes a tagged GitHub Release.

## App details
- Package: `com.pickup.app`
- Minimum Android: API 29 (Android 10)
- Target Android: API 36
- The app includes call screening, voice assistant, call actions, SMS replies, notification announcements, widget, offline tile, and optional encrypted call-log / remote-command sync.

## Permissions and setup
CallPilot requires explicit Android permissions and system roles for call screening, notifications, contacts, microphone, and SMS features. Android may restrict call-answering and background microphone behavior by device manufacturer. Review each in-app setup prompt and grant only the permissions needed for features you enable.

## Firebase
Cloud call logs and remote commands use the existing NIR8 Firebase project and its Firestore security rules. The Vault Admin console can read the same encrypted call logs and issue commands using the existing administrator account. This repository separation does not create a separate Firebase backend.
