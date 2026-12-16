# FileMind feature list

- P1：蓝牙近场互传：附近设备发现、发送方选文件、接收方明确同意、传输进度、取消/重试、断点续传、完整性校验、保存到指定目录、传输记录、限时可见、拒绝不泄露、前台可见操作、不静默后台传输。
- P2：扩展传输：局域网互传、扫码配对、跨设备剪贴板、批量传文件夹。

P1 hardening: expired consent dialogs are dismissed; active resume sidecars are retained; stale partials are pruned; SAF destination bytes are read back and SHA-256 verified; receiver staging uses app-private persistent files.

P1 acceptance invariant: receiver approval must occur before opening the source stream, hashing the file, or sending any file bytes. The pre-consent request is limited to transfer ID, sanitized display name, MIME type, and size.


V1.4 reliability: source stream length is verified against provider metadata before sending the digest; filename sanitization removes additional Unicode bidirectional controls; Bluetooth accept-loop captures the listening socket safely during visibility expiry and shutdown; regression suite expanded to 16 core tests.


V1.5 lifecycle reliability: worker interruption during backgrounding no longer proceeds into final file save; digest and SAF copy/read-back observe thread interruption; interrupted receiver work preserves acknowledged partial data and resume metadata; regression suite expanded to 18 core tests.


V1.6 batch sending: multi-select up to 100 local documents; persistent read grants; immutable queue with aggregate size and duplicate-ID validation; sequential one-file-per-session delivery; per-file receiver approval; per-file failure isolation; cancel batch and pause queue on backgrounding. Core tests: 23.


V1.6.1 hardening: cancellation token is signalled immediately from UI and is attached to the client before Bluetooth connect; backgrounding/cancel before worker start cannot allow the queued transfer to start later. Core tests: 24.
\n\nV1.7 folder transfer: select one SAF folder, recursively enumerate metadata, cap at 100 files / 16 levels / 500 directories / 5,000 document entries, deduplicate provider document IDs, preserve relative path in flattened safe filenames, resolve case-insensitive filename collisions, and hand off to existing one-connection batch transfer with per-file consent. Core tests: 27.\n

V1.8 folder restoration: protocol V2 relative-path metadata for folder entries; V1 frames retained for ordinary single files and manually selected batches; V1.8 receiver accepts both versions; SAF writer recreates nested directories inside the selected tree, rejects traversal and ambiguous/file conflicts, resolves per-folder filename collisions, and binds resume state to the relative path. Core tests: 35.


V1.8.1: complete local file-and-directory inventory; directory-only folder selections; V3 bounded empty-directory manifest; explicit receiver approval before SAF directory creation; files continue to require independent approval; parent-first idempotent folder creation; manifest path/count/aggregate-length validation. Core tests: 42.


V1.8.2: SQLite v2 durable folder tasks; ordered item manifest and stable transfer IDs; crash recovery of RUNNING tasks to PAUSED; explicit task selection and SAF reauthorization; per-file status/progress snapshots; skip completed files only when provider modification time is present and unchanged; resume partial files using existing receiver SHA-256 validation after fresh consent; persist empty-directory acknowledgement. Core tests: 52.


V1.8.2 reliability addition: receiver-side compact completion receipts make retries idempotent across the ambiguous window where the destination save succeeds but the sender loses the final result. Fresh consent and SHA-256 comparison are still required; changed content invalidates the receipt.
