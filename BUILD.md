# Build and release notes

- Gradle: 8.11.1
- Android Gradle Plugin: 8.9.1
- JDK: 17
- compileSdk: 35
- minSdk: 24
- targetSdk: 35
- App version: 1.8.2 (versionCode 10)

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

## V1.6 batch transfer

- System document picker supports multi-select; read grants are persisted for each selected URI.
- Batch plan is immutable, preserves picker order, caps a batch at 100 files, totals file sizes and rejects duplicate transfer IDs.
- Files are sent sequentially as independent per-file protocol sessions over one secure RFCOMM connection per batch; each file still requires a fresh receiver approval. Receiver approval remains per file; no file bytes are opened before that file is approved.
- A failure on one file does not automatically discard the remaining queue. User cancellation stops the current transfer and the rest of the queue; leaving the foreground pauses the queue, including the gap between files.
- Core regression tests: 23.

## V1.6.1 cancellation hardening

- The batch cancellation token is cancelled immediately by the UI, including before the worker begins connecting.
- The RFCOMM client publishes the cancellation token before `connect()` and checks it again after connection; cancelling a stalled pairing attempt closes the socket and prevents a later queue start.
- Regression test proves a pre-cancelled sender emits no request frame and never opens the selected source.
- Core regression tests: 24.

## V1.7 recursive folder transfer

- Source-folder selection uses the Android Storage Access Framework with a persisted read-only tree grant.
- Recursive scan is metadata-only; no file stream or digest is opened during scanning.
- Limits: 100 files, 16 directory levels, 500 directories and 5,000 document entries.
- Relative paths are flattened into safe filenames; duplicate names are resolved case-insensitively. The receiving side still writes into the user-selected destination root; native folder recreation is not part of this increment.
- Folder files use the existing one-RFCOMM-connection batch sender and remain subject to separate receiver approval.
- Core regression tests: 27.

## V1.8 folder structure restoration

- Folder requests carry a validated relative path using protocol V2. Ordinary single-file and manually selected batch items continue to use the original V1 request frame.
- V1.8 receivers accept V1 and V2 requests. A V1.8 sender's folder-path transfer requires a V1.8 receiver; V1.7 receivers can still receive ordinary V1 single-file/batch transfers.
- The SAF destination writer recreates nested directories only below the user-selected destination tree URI. It reuses an unambiguous existing directory, rejects file/directory name conflicts, and uses collision-safe names per destination folder.
- Resume sidecars include the relative path; partial bytes from a different destination path are never reused.
- Relative paths reject absolute paths, drive prefixes, empty components, dot/dot-dot traversal, more than 16 components, or more than 1,024 characters.
- Core regression tests: 35.

## V1.8.1 empty-directory restoration and folder inventory

- The SAF scanner now retains a complete local inventory of every file and directory, while continuing to read metadata only and never opening file content during scanning.
- Empty directory subtrees are identified separately from directories containing files. Directory-only folder selections are valid; a truly empty selected root is reported as having no transferable content.
- A bounded V3 control frame carries only empty relative directory paths (up to 500 paths / 32,768 total path characters). The receiver must explicitly approve this manifest before the SAF writer creates the directories beneath the user-selected destination root.
- File requests continue to require separate per-file consent. No file names, sizes, hashes or content bytes are included in the directory manifest; hashes and file bytes remain behind the per-file approval gate.
- Folder manifest creation is idempotent: already existing unambiguous directories are reused. The receiver acknowledges the exact number of directory paths it resolved/created; the sender rejects a mismatched count. Path traversal, absolute paths, duplicate case-insensitive paths, file/directory conflicts, and provider failures fail closed.
- V1 and V2 file request frames are unchanged. Empty-directory manifest transfers require V1.8.1 on the receiving device; V1.8.1 receivers continue to accept V1.8 file requests.
- Core regression tests: 42.

## V1.8.2 durable folder task resume

- TransferHistoryDb migrates from SQLite schema v1 to v2 without deleting existing transfer history. New `folder_tasks` and `folder_task_items` tables store task state, peer label, the user-selected SAF tree URI, ordered relative file metadata, stable transfer IDs, optional provider last-modified timestamps, and per-item status/progress.
- The task is committed atomically before the Bluetooth connection begins. Background interruption marks the active item INTERRUPTED and task PAUSED; process death is recovered on the next app launch by converting stale RUNNING rows to PAUSED/INTERRUPTED.
- The user explicitly selects a resumable task, verifies/re-authorizes the same SAF tree if needed, and reconnects to a visible receiver. Inventory mismatches fail closed instead of silently binding old transfer IDs to different files.
- Successfully completed files are skipped only when the provider supplies an unchanged, non-zero last-modified timestamp. If that metadata is missing or changed, the item is conservatively queued again with its stable transfer ID; the receiver revalidates partial data by SHA-256 only after fresh per-file consent.
- The exact empty-directory relative paths are persisted and compared on resume, so same-count directory renames are not silently accepted. Completion is persisted after the receiver acknowledges the full manifest. Remaining directories are requested again only when not yet confirmed; SAF directory creation remains idempotent.
- User-cancelled tasks remain visible as resumable jobs; resuming them is always a new explicit user action and the receiver asks for consent again.
- The receiver writes a compact completion receipt (transfer ID, size, SHA-256 only) after a successful destination save. If the sender loses the final result and retries the same ID, the receiver requires fresh consent, compares the newly supplied hash, and returns success without saving a duplicate. Changed content invalidates the receipt and follows the normal verified save path.
- Progress snapshots are written at 1 MiB intervals to avoid a database write for every 32 KiB ACK. Receiver ACKed staging data remains the authoritative byte-level resume point.
- Core regression tests: 52. Physical Bluetooth and OEM SAF behavior still require two real devices.
