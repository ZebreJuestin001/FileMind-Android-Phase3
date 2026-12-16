# Nearby Transfer Engine P1.8.2

Reusable Android Java library for FileMind Bluetooth Classic file transfer.

## Security invariant

`UriTransferSource.prepare()` reads only SAF provider metadata (`DISPLAY_NAME`, `SIZE`, MIME type and, if needed, descriptor length). It does not open or read the file content. `OutgoingTransferSession.send(TransferRequest, SourceProvider, ...)` first sends the request and waits for the receiver's approval. Only after approval does it call `SourceProvider.open()` to compute SHA-256, negotiate resume, and open a second stream for transfer. A rejected/expired request never opens the source stream.

A pre-consent file request contains only the transfer UUID, sanitized display name, MIME type, size, and (for folder transfers) a validated relative directory path. Empty-directory paths are sent in a separate bounded manifest that requires its own explicit receiver approval. No absolute source path, digest, or file bytes are sent in that manifest; file bytes and hashes remain behind each file's consent gate.

## Components

- `BluetoothPermissionPolicy`: Android version-aware sender/receiver permissions.
- `BluetoothDiscoveryController`: foreground Classic discovery.
- `BluetoothVisibility`: explicit system discoverability intent, default 120 seconds, capped at 300. Expiry stops accepting new peers but allows an already accepted transfer to finish.
- `BluetoothRfcomm`: secure RFCOMM sockets only.
- `ReceiverConsentGate`: UI decision bridge; timeout rejects and dismisses the pending consent dialog; late UI taps cannot reverse an expired decision.
- `OutgoingTransferClient` / `IncomingTransferServer`: socket lifecycle.
- `OutgoingTransferSession` / `IncomingTransferSession`: protocol, resume, chunk ACKs and final SHA-256.
- `SafDirectoryWriter`: write verified file to a user-selected SAF tree.
- `TransferHistoryDb`: minimal local history and interrupted transfer lookup.
- App-level batch queue: multi-selects up to 100 documents and sends them sequentially as independent per-file protocol sessions over one secure RFCOMM connection per batch. Receiver approval remains per file; a single failed file does not discard the rest of the queue.

## Transfer protocol

- 32 KiB chunks; CRC32 per chunk.
- Receiver writes and `fsync`s each accepted chunk before ACK.
- Receiver keeps acknowledged partial data after link loss; explicit user cancel deletes it. Active partial files retain their sidecar metadata even if the sidecar itself is older than seven days; only stale partials and orphaned stale sidecars are pruned.
- Retry uses the same transfer UUID and requires a new receiver approval. Partial data is reused only if transfer UUID, name, size and SHA-256 match.
- Final SHA-256 is recalculated on the receiver before saving to SAF. The SAF destination is then read back and hashed again before success is reported. Source hashing, receiver verification and SAF read-back hashing are cancellable. Worker-thread interruption (for example, when the foreground Activity leaves the screen) is non-destructive: hashing checks interruption between reads, a partially created SAF destination is removed, and the receiver's acknowledged staging file plus sidecar remain available for a later newly approved retry.

## Android compatibility

`minSdk 24`, `compileSdk 35`. Android 7–11 uses legacy Bluetooth permissions and fine location at runtime for Classic discovery. Android 12+ uses `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, and receiver-side `BLUETOOTH_ADVERTISE`. SAF is used instead of broad storage permission.

Both devices must run FileMind and support Bluetooth Classic/RFCOMM. BLE-only devices and iOS RFCOMM are unsupported. This is not generic Bluetooth OPP interoperability.

## Integration

Include `:nearby-transfer` in `settings.gradle` and `implementation project(':nearby-transfer')` in the app module. See the root README and `app/src/main/java/com/filemind/app/MainActivity.java` for the P1 UI integration.

## Tests

Run `./tests/run-core-tests.sh` (27 core tests). Android Gradle build and APK artifact publication are performed by `.github/workflows/android.yml`. Physical radio tests still require two real Android devices.

V1.6.1: the sender cancellation token is active before RFCOMM connect and is checked again after connect, so cancellation/backgrounding during pairing cannot start a file transfer afterward.

V1.7 adds `SafFolderScanner` for bounded, metadata-only recursive SAF tree scans. It limits the manifest to 100 files, 16 levels, 500 directories and 5,000 entries; flattened filenames preserve the relative path and resolve case-insensitive collisions. File streams remain unopened until the receiver approves each item.

## V1.8 folder structure restoration

- Requests without a relative path retain the original V1 wire format. Folder entries use V2 and carry a validated relative directory path in the pre-consent request metadata; no absolute source path, file bytes or digest is sent.
- The receiver decodes both V1 and V2. Folder-path sending requires V1.8 on the receiving device; ordinary V1 single-file and manually selected batch transfers remain compatible with V1.7 receivers.
- SafDirectoryWriter creates or reuses relative directories only beneath the user's selected SAF tree. It rejects traversal, absolute paths, ambiguous directory matches and file/directory conflicts.
- The resume sidecar binds the partial transfer to its relative directory path as well as the file ID, name, size, MIME type and digest.
- Run ./tests/run-core-tests.sh (42 core tests).

## V1.8.1 empty-directory manifest

- SafFolderScanner builds a complete local inventory of file and directory entries without opening source streams. It identifies directory subtrees with no files, including nested empty folders.
- Directory-only folder selections are supported. A selected root with no files and no child directories is rejected as empty.
- The sender may send a V3 control frame containing only the bounded list of empty relative directory paths. It does not include file names, sizes, hashes or content bytes.
- ReceiverConsentGate presents the directory list for a separate explicit approval. Only after approval does SafDirectoryWriter create/reuse directories beneath the user-selected SAF tree. File entries still require independent per-file approval before the source is opened.
- The manifest is bounded to 500 paths and 32,768 aggregate path characters. Paths reject traversal/absolute forms and case-insensitive duplicates. Directory creation is idempotent, so a retry can safely reuse folders already created before a provider failure. The receiver acknowledges the exact number of directory paths resolved/created; the sender verifies that count before continuing with file transfers.
- V1 and V2 file request frames remain unchanged. Empty-directory manifest sending requires a V1.8.1 receiver; a V1.8.1 receiver accepts V1.8 file requests.

## V1.8.2 durable folder task resume

- `TransferHistoryDb` migrates to SQLite schema v2 and adds durable `folder_tasks` / `folder_task_items` tables. Existing transfer history is preserved.
- Task creation and ordered item identity are persisted transactionally before connecting. Stable transfer UUIDs are restored after app restart so the receiver can continue from its acknowledged `.part` prefix.
- A stale RUNNING task is converted to PAUSED and its active item to INTERRUPTED on next launch. User action is required to choose the task, revalidate/re-authorize the same SAF tree and reconnect to a visible receiver.
- Completed items are skipped only when the provider supplies a matching non-zero last-modified timestamp. Providers that omit timestamps cause conservative retransfer using the same transfer ID; the receiver checks the digest after explicit consent before reusing partial data.
- The task persists the exact empty-directory path list and acknowledgement. Resume compares the complete path list (not only the count) and does not repeat the V3 manifest once the receiver has confirmed it. User-stopped tasks remain resumable only after an explicit later selection.
- After a verified destination save, the receiver writes a compact `.done` receipt containing only transfer ID, size and SHA-256. A retry after a lost final RESULT still requires fresh consent and hash exchange; matching receipts return success without duplicating the destination write. Changed content invalidates the receipt and uses the normal save path.
- Progress snapshots are throttled to at most one write per MiB or the final byte count; receiver-side fsynced ACK offsets remain the authoritative resume position.
- Run `./tests/run-core-tests.sh` (52 core tests). Android build is validated by GitHub Actions; physical two-device and OEM SAF testing remains outstanding.
