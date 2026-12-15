# Build and release notes

- Gradle: 8.11.1
- Android Gradle Plugin: 8.9.1
- JDK: 17
- compileSdk: 35
- minSdk: 24
- targetSdk: 35
- App version: 1.5.0 (versionCode 4)

Run `gradle :app:assembleDebug`. The CI workflow runs the same command on GitHub-hosted Ubuntu with Android SDK Platform 35 and publishes `app-debug.apk` as the `filemind-debug-apk` artifact.

The current repository contains the Android app and reusable Nearby Transfer library. It is a clean baseline created because undocumented legacy Phase 1–3 source was not available when the project was bootstrapped; it does not claim to restore unseen legacy features.

## V1.4 reliability updates

- Bluetooth listener shutdown/visibility-expiry race fixed by snapshotting the server socket under the lifecycle monitor.
- Actual source stream length is checked during SHA-256 preflight against the document provider's advertised size; mismatch fails before the hash or payload is sent.
- Additional Unicode bidirectional formatting marks are stripped from display filenames.
- Core regression tests: 16.

## V1.5 lifecycle reliability updates

- Foreground worker interruption is distinct from explicit user cancellation. SHA-256 and SAF destination work check thread interruption at read/copy boundaries without clearing the interrupt flag.
- Receiver interruption during final verification preserves the acknowledged `.part` file and resume sidecar. Explicit cancel still deletes them.
- SAF temporary output is removed if a background interruption occurs during copy or read-back verification.
- Core regression tests: 18.
