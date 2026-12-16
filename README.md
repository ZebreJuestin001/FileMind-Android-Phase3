# FileMind — Android Phase 3 baseline + Nearby Transfer P1.8.2

> This repository contains a clean Android Studio baseline with the Nearby Transfer Engine integrated as a reusable library. It does **not** claim to restore undocumented legacy Phase 1–3 features that were not available when the baseline was bootstrapped.

## Delivered in this baseline

- Native Android Java application shell (`app/`) with a simple foreground UI.
- Nearby Bluetooth file transfer library (`nearby-transfer/`) using Bluetooth Classic + secure RFCOMM.
- Device discovery, single/multi-file selection (up to 100 items), target confirmation, per-file receiver consent, sequential send queue, progress, cancellation, retry/resume protocol, CRC32 chunk checks, SHA-256 final verification, SAF destination directory, and local SQLite history.
- Visibility is off by default. Receiver visibility is requested only after the user taps the receive action, using Android's system discoverability confirmation for 120 seconds (bounded by 300 seconds). Expiry stops new incoming connections but does not kill an already accepted transfer.
- No silent background scan or transfer. Leaving the foreground closes sockets and preserves acknowledged partial data for a later, newly approved retry. The receiver can cancel an active transfer; long hashing and destination verification also observe cancellation.
- Source bytes and SHA-256 are not opened/calculated until the receiver explicitly accepts each file offer. A file request discloses only its transfer ID, sanitized name, MIME type, size, and (for folder transfers) relative directory path. Empty-directory paths are sent separately as a bounded manifest and require their own receiver approval before any directories are created. The app reads size/name/type from provider metadata and refuses providers that cannot report size without reading file bytes.
- Interrupted sends can be retried against the same visible peer and filename/size. The previous transfer ID is reused; the receiver revalidates the digest after fresh consent before reusing its partial file.
- V1.4 rejects document providers whose actual stream length differs from the advertised size before sending the content hash or any file chunks. Bluetooth listener expiry/close now captures the active server socket safely to avoid a null-field race.
- V1.5 treats foreground worker shutdown as a non-destructive interruption: long SHA-256 and SAF save/read-back work checks worker interruption and aborts at the next available I/O boundary, temporary destination documents are removed, and already-ACKed staging data plus resume metadata remain available for a newly approved retry.
- V1.6 adds an immutable batch plan with file-count/aggregate-size validation, duplicate transfer-ID rejection, persisted read grants for every selected URI, sequential per-file Bluetooth sessions, and whole-queue cancellation/background pause, including cancellation during the pre-connect window. Each file keeps the existing consent-before-open protocol.
- V1.7 adds recursive SAF source-folder selection and a bounded metadata-only scan.
- V1.8 restores the original relative folder structure at the receiver. Folder entries use protocol V2 with a validated relative path; the receiver creates directories only under the explicitly selected SAF destination tree, reuses existing directories, rejects file/directory conflicts, and resolves filename collisions within the correct directory. V1 single-file frames remain unchanged, and V1.8 receivers accept both V1 and V2. Folder-path transfers require a V1.8 receiver.
- V1.8.1 adds a complete local folder inventory and consent-gated empty-directory recreation. The sender transmits only the bounded list of empty relative directory paths in a V3 control frame; the receiver explicitly approves it before creating folders inside the chosen SAF destination. Files remain separately approved one by one, and their contents remain unopened until consent. Directory-only folders are supported.
- V1.8.2 adds durable folder-transfer jobs in SQLite. A task stores its selected SAF tree URI, peer label, ordered relative file inventory, stable transfer IDs, per-file status, last acknowledged progress snapshot, and the exact empty-directory path list plus its completion state. Explicitly stopped jobs remain resumable after a later user choice. The receiver also writes a compact completion receipt keyed by transfer ID, size and SHA-256, so a retry after a lost final result does not save the same file twice. On restart, stale RUNNING tasks recover as PAUSED; the user explicitly chooses a task and reconnects to the peer. Completed files are skipped only when the SAF provider supplies an unchanged non-zero last-modified timestamp. Otherwise the same transfer ID is reused and the receiver validates any partial by SHA-256 after fresh consent. Source tree grants are checked and reauthorization requires selecting the same tree.
- GitHub Actions builds a Debug APK and uploads it as a workflow artifact.

## P1 / P2 feature list

- **P1:** Bluetooth nearby transfer: device discovery, both-side intent, receiver's explicit approval, progress, retry/resume, integrity verification, transfer history, time-limited visibility, privacy-preserving rejection.
- **P2:** LAN transfer, QR pairing, cross-device clipboard, and other future transfer modes.

## Android compatibility

- `minSdk 24`, `compileSdk 35`, `targetSdk 35`.
- Android 7–11: legacy Bluetooth permissions; `ACCESS_FINE_LOCATION` runtime permission is requested for Classic discovery.
- Android 12+: runtime `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, and (receiver) `BLUETOOTH_ADVERTISE`.
- Android 11+: system Storage Access Framework is used for source selection and destination directory permission; no `MANAGE_EXTERNAL_STORAGE`.
- Both peers must run a compatible FileMind build and support Bluetooth Classic/RFCOMM. This is not generic OPP interoperability and does not support iOS RFCOMM. BLE-only hardware cannot use this transport.

## Build locally

Install JDK 17, Android SDK Platform 35, Build Tools 35.0.0, and Gradle 8.11.1 or use Android Studio:

```bash
gradle :app:assembleDebug
gradle :nearby-transfer:assembleRelease
./tests/run-core-tests.sh
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Tests and evidence

`tests/run-core-tests.sh` runs deterministic pure-Java protocol and resume-retention tests without Android hardware (50/50 expected after this change). GitHub Actions separately runs Android Gradle compilation and produces the APK artifact. Real Bluetooth pairing/throughput, OEM ROM compatibility, and physical-device storage-provider behavior still require two physical Android devices; a passing JVM test is not evidence of a radio test.

## Security boundaries

- The receiver's consent is per transfer request and per retry; expired dialogs are dismissed and late taps cannot approve a timed-out request.
- Pairing approval is not file-receive approval.
- No source bytes or digest are accessed before per-file receiver approval. Folder file requests disclose only validated relative paths; empty-directory paths are disclosed in a separate bounded manifest requiring explicit approval. No absolute source path is transmitted.
- Secure RFCOMM only; no insecure fallback.
- No Bluetooth MAC address or absolute source path is stored in transfer history; folder-relative display paths may be retained for transfer identification.
- Receiver writes into app-private persistent staging, verifies SHA-256, then copies to the user-selected SAF directory and reads the saved object back for a second SHA-256 check. Abandoned partials older than seven days are pruned without discarding active resume sidecars.
- No background service is started in P1.

## Project structure

```text
app/                 Native Android app and foreground UI
nearby-transfer/     Reusable Bluetooth transfer library
tests/               Pure Java protocol and state-machine tests
.github/workflows/   Android CI and APK artifact build
```
