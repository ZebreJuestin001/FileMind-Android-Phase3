# Build and release notes

- Gradle: 8.11.1
- Android Gradle Plugin: 8.9.1
- JDK: 17
- compileSdk: 35
- minSdk: 24
- targetSdk: 35
- App version: 1.4.0 (versionCode 3)

Run `gradle :app:assembleDebug`. The CI workflow runs the same command on GitHub-hosted Ubuntu with Android SDK Platform 35 and publishes `app-debug.apk` as the `filemind-debug-apk` artifact.

The current repository contains the Android app and reusable Nearby Transfer library. It is a clean baseline created because undocumented legacy Phase 1–3 source was not available when the project was bootstrapped; it does not claim to restore unseen legacy features.

## V1.4 reliability updates

- Bluetooth listener shutdown/visibility-expiry race fixed by snapshotting the server socket under the lifecycle monitor.
- Actual source stream length is checked during SHA-256 preflight against the document provider's advertised size; mismatch fails before the hash or payload is sent.
- Additional Unicode bidirectional formatting marks are stripped from display filenames.
- Core regression tests: 16.
