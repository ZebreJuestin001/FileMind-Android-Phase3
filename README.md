# FileMind — Android Phase 3 baseline + Nearby Transfer P1

This repository was empty when this implementation started (0 KB, no commits or branches). This commit creates a new Android Studio Java baseline and integrates a Bluetooth Classic/RFCOMM transfer app. It does not claim to restore undocumented legacy Phase 1–3 code that was not present in the repository.

## P1 delivered
- Discover nearby FileMind peers and select a user-picked file.
- Sender confirms the target; receiver must explicitly accept each request.
- Before consent, only transfer ID, sanitized display name, MIME type and size are sent. The source stream is not opened and SHA-256 is not calculated until acceptance.
- Progress, explicit cancel, interrupted retry/resume, CRC32 chunks, SHA-256 final verification.
- User-selected SAF destination directory and local SQLite transfer history.
- Default invisible; user explicitly enables system discoverability for 120 seconds (system maximum 300 seconds).
- Foreground-only; leaving the screen closes sockets. No silent background scanning or receiving.

## P2 backlog
- LAN transfer, QR pairing, cross-device clipboard and folder batch transfer.

## Compatibility
- minSdk 24 / compileSdk 35 / targetSdk 35.
- Android 7–11: legacy Bluetooth permissions; fine location runtime permission for Classic discovery.
- Android 12+: BLUETOOTH_SCAN, BLUETOOTH_CONNECT and receiver-side BLUETOOTH_ADVERTISE.
- SAF file selection and destination folder permission; no MANAGE_EXTERNAL_STORAGE.
- Both devices need compatible FileMind builds and Bluetooth Classic/RFCOMM. BLE-only devices and iOS RFCOMM are not supported; this is not generic OPP interoperability.

## Build
The workflow reconstructs the source bundle, runs 10 pure-Java protocol tests, builds the Debug APK and publishes source/APK artifacts. Local build requires JDK 17, Gradle 8.11.1 and Android SDK Platform 35:
`gradle :app:assembleDebug :nearby-transfer:assembleRelease`

Physical pairing and radio transfer still require two real Android devices.