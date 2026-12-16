import com.filemind.nearby.core.*;

import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

public final class CoreTests {
    public static void main(String[] args) throws Exception {
        testTransferBatchSummaryAndOrder();
        testTransferBatchRejectsEmptyAndOversizedPlans();
        testTransferBatchRejectsDuplicateIds();
        testFolderNamesPreserveRelativePath();
        testFolderNamesAvoidCaseInsensitiveCollisions();
        testFolderNamesSanitizeTraversalAndStayBounded();
        testRelativePathNormalization();
        testRelativePathRejectsTraversalAndAbsolute();
        testRelativePathEnforcesDepthAndLengthLimits();
        testFolderDirectoryManifestNormalizesAndOrders();
        testFolderDirectoryManifestIdentifiesEmptySubtrees();
        testFolderTaskResumableStatuses();
        testFolderTaskItemResumeStatuses();
        testFolderTaskSkipsOnlyUnchangedCompletedItems();
        testFolderTaskChangedItemIsNotSkipped();
        testFolderTaskWithoutTimestampIsNotSkipped();
        testFolderTaskSuccessfulTerminalItems();
        testFolderTaskRunOutcomePriority();
        testFolderTaskInterruptionClassification();
        testCompletedReceiptPreventsDuplicateSave();
        testCompletedReceiptDoesNotHideChangedContent();
        testFolderDirectoryManifestRejectsUnsafeAndDuplicatePaths();
        testFolderDirectoryManifestEnforcesBounds();
        testFolderDirectoryManifestProtocolRoundTrip();
        testFolderDirectoryManifestDecisionRoundTrip();
        testLegacyDestinationWriterRejectsDirectoryManifest();
        testProtocolV1RequestCompatibility();
        testProtocolV2FolderRequestRoundTrip();
        testFolderPathReachesDestinationWriter();
        testFolderPathMismatchDoesNotReusePartial();
        testLegacyDestinationWriterRejectsFolderPaths();
        testSenderHonorsCancellationBeforeRequest();
        testMultipleFileSessionsShareConnection();
        testRejectedBatchItemDoesNotBlockNextSession();
        testMetadataSanitization();
        testResumeSidecarRetainedForActivePartial();
        testExpiredPartialsArePruned();
        testDigestHonorsCancellation();
        testDigestHonorsThreadInterruption();
        testDigestRejectsAdvertisedLengthMismatch();
        testReceiverPreservesPartialWhenWorkerInterruptedAfterFinalAck();
        testSenderRejectsSourceSizeMismatchBeforeHashFrame();
        testReceiverCancelAfterFinalAckDeletesPartial();
        testStateMachineApprovalGate();
        testChunkCrcRejectsCorruption();
        testEndToEndTransferAndSha256();
        testRejectSendsNoFileBytes();
        testRejectedOfferNeverOpensSource();
        testApprovedOfferOpensSourceOnlyAfterConsent();
        testInterruptedTransferResumesAtLastAck();
        testHashMismatchNeverSaves();
        testCancelFrameIsRecognized();
        System.out.println("PASS 52/52 core tests");
    }

    private static void testTransferBatchSummaryAndOrder() {
        TransferRequest first = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "first.txt", "text/plain", 120);
        TransferRequest second = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "second.bin", "application/octet-stream", 880);
        TransferBatch batch = new TransferBatch(Arrays.asList(first, second));
        check(batch.size() == 2, "batch reports file count");
        check(batch.totalBytes() == 1000, "batch reports aggregate byte count");
        check(batch.get(0) == first && batch.get(1) == second, "batch preserves queue order");
        boolean immutable = false;
        try { batch.asList().add(first); } catch (UnsupportedOperationException expected) { immutable = true; }
        check(immutable, "batch request list is immutable");
    }

    private static void testTransferBatchRejectsEmptyAndOversizedPlans() {
        boolean emptyRejected = false;
        try { new TransferBatch(java.util.Collections.emptyList()); }
        catch (IllegalArgumentException expected) { emptyRejected = "BATCH_EMPTY".equals(expected.getMessage()); }
        check(emptyRejected, "empty batch is rejected");

        java.util.List<TransferRequest> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i <= TransferBatch.MAX_FILES; i++) {
            tooMany.add(new TransferRequest(java.util.UUID.randomUUID().toString(),
                    "file-" + i + ".bin", "application/octet-stream", i));
        }
        boolean oversizedRejected = false;
        try { new TransferBatch(tooMany); }
        catch (IllegalArgumentException expected) { oversizedRejected = "BATCH_TOO_MANY_FILES".equals(expected.getMessage()); }
        check(oversizedRejected, "batch over 100 files is rejected");
    }

    private static void testTransferBatchRejectsDuplicateIds() {
        String id = java.util.UUID.randomUUID().toString();
        TransferRequest first = new TransferRequest(id, "first.txt", "text/plain", 1);
        TransferRequest duplicate = new TransferRequest(id, "second.txt", "text/plain", 2);
        boolean rejected = false;
        try { new TransferBatch(Arrays.asList(first, duplicate)); }
        catch (IllegalArgumentException expected) { rejected = "BATCH_DUPLICATE_TRANSFER_ID".equals(expected.getMessage()); }
        check(rejected, "duplicate transfer IDs are rejected");
    }

    private static void testFolderNamesPreserveRelativePath() {
        java.util.Set<String> used = new java.util.HashSet<>();
        String name = FolderTransferNames.allocate("Photos/2026", "image.jpg", used);
        check("Photos__2026__image.jpg".equals(name), "folder path is retained in flattened filename");
        check(!name.contains("/") && !name.contains("\\\\"), "flattened filename has no path separators");
    }

    private static void testFolderNamesAvoidCaseInsensitiveCollisions() {
        java.util.Set<String> used = new java.util.HashSet<>();
        String first = FolderTransferNames.allocate("Photos/2026", "image.jpg", used);
        String second = FolderTransferNames.allocate("photos/2026", "IMAGE.JPG", used);
        check(first.equals("Photos__2026__image.jpg"), "first flattened filename remains readable");
        check(second.equals("photos__2026__IMAGE (1).JPG"), "case-insensitive collision receives a suffix");
        check(used.size() == 2, "folder filename keys are tracked uniquely");
    }

    private static void testFolderNamesSanitizeTraversalAndStayBounded() {
        java.util.Set<String> used = new java.util.HashSet<>();
        String unsafe = FolderTransferNames.allocate("../private//..", "../secret.txt", used);
        check(!unsafe.contains("/") && !unsafe.contains("\\\\"), "unsafe relative path separators are removed");
        check(!unsafe.startsWith("."), "dot-prefixed traversal names are removed");
        String longLeaf = "x".repeat(220) + ".extremelylongextension";
        String first = FolderTransferNames.allocate("root/subfolder", longLeaf, used);
        String duplicate = FolderTransferNames.allocate("root/subfolder", longLeaf, used);
        check(first.length() <= 180, "flattened filename is limited to 180 characters");
        check(duplicate.length() <= 180, "collision suffix respects 180 character limit");
        check(!first.equals(duplicate), "long duplicate filename still receives unique suffix");
        check(FolderTransferNames.MAX_DEPTH == 16, "folder scanner depth limit is explicit");
    }

    private static void testRelativePathNormalization() {
        String windowsStyle = "Photos" + ((char) 92) + "2026/Trips";
        check("Photos/2026/Trips".equals(TransferMetadata.sanitizeRelativePath(windowsStyle)),
                "relative path separators are normalized");
        check("".equals(TransferMetadata.sanitizeRelativePath(null)),
                "missing relative path remains an ordinary single file");
        check("".equals(TransferMetadata.sanitizeRelativePath("   ")),
                "blank relative path remains an ordinary single file");
    }

    private static void testRelativePathRejectsTraversalAndAbsolute() {
        String[] invalid = {
                "../escape", "Photos/../../escape", "/absolute/path", "\\\\server\\share",
                "C:/Windows/System32", "Photos//2026", "Photos/", "Photos/./2026"
        };
        for (String path : invalid) {
            boolean rejected = false;
            try { TransferMetadata.sanitizeRelativePath(path); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "unsafe relative path rejected: " + path);
        }
    }

    private static void testRelativePathEnforcesDepthAndLengthLimits() {
        String tooDeep = String.join("/", java.util.Collections.nCopies(
                TransferMetadata.MAX_RELATIVE_PATH_DEPTH + 1, "d"));
        boolean depthRejected = false;
        try { TransferMetadata.sanitizeRelativePath(tooDeep); }
        catch (IllegalArgumentException expected) { depthRejected = "RELATIVE_PATH_TOO_DEEP".equals(expected.getMessage()); }
        check(depthRejected, "relative path depth is bounded");

        String longSegment = "x".repeat(180);
        String tooLong = String.join("/", java.util.Collections.nCopies(6, longSegment));
        boolean lengthRejected = false;
        try { TransferMetadata.sanitizeRelativePath(tooLong); }
        catch (IllegalArgumentException expected) { lengthRejected = "RELATIVE_PATH_TOO_LONG".equals(expected.getMessage()); }
        check(lengthRejected, "relative path total length is bounded");
    }

    private static void testFolderDirectoryManifestNormalizesAndOrders() {
        FolderDirectoryManifest manifest = new FolderDirectoryManifest(Arrays.asList(
                "Z/Empty", "A/B", "Z", "A"));
        check(manifest.size() == 4, "directory manifest retains every empty directory path");
        check(manifest.paths().get(0).equals("A") && manifest.paths().get(1).equals("Z"),
                "directory manifest orders parent-level paths first");
        check(manifest.paths().get(2).equals("A/B") && manifest.paths().get(3).equals("Z/Empty"),
                "directory manifest orders nested paths deterministically");
        boolean immutable = false;
        try { manifest.paths().add("mutate"); }
        catch (UnsupportedOperationException expected) { immutable = true; }
        check(immutable, "directory manifest path list is immutable");
    }

    private static void testFolderDirectoryManifestIdentifiesEmptySubtrees() {
        FolderDirectoryManifest manifest = FolderDirectoryManifest.emptySubtrees(
                Arrays.asList("Projects", "Projects/Empty", "Projects/Docs",
                        "OnlyEmpty", "OnlyEmpty/Nested"),
                new java.util.HashSet<>(Arrays.asList("projects", "projects/docs")));
        check(manifest.size() == 3, "empty subtree derivation retains nested empty folders");
        check(manifest.paths().contains("Projects/Empty"),
                "empty child beside files is retained even when its parent is populated");
        check(manifest.paths().contains("OnlyEmpty") && manifest.paths().contains("OnlyEmpty/Nested"),
                "empty parent and nested empty directory are both retained");
        check(!manifest.paths().contains("Projects"),
                "directory containing files is not treated as empty");
    }

    private static void testFolderTaskResumableStatuses() {
        check(FolderTransferTaskState.canResumeTask("READY"), "ready folder task can resume");
        check(FolderTransferTaskState.canResumeTask("PAUSED"), "paused folder task can resume");
        check(FolderTransferTaskState.canResumeTask("PARTIAL"), "partial folder task can resume");
        check(!FolderTransferTaskState.canResumeTask("COMPLETED"), "completed folder task is not resumable");
        check(FolderTransferTaskState.canResumeTask("CANCELLED"), "user-stopped folder task can be resumed explicitly later");
    }

    private static void testFolderTaskItemResumeStatuses() {
        check(FolderTransferTaskState.canResumeItem("PENDING"), "pending item remains in resume queue");
        check(FolderTransferTaskState.canResumeItem("INTERRUPTED"), "interrupted item remains in resume queue");
        check(FolderTransferTaskState.canResumeItem("FAILED"), "failed item can be retried by explicit resume");
        check(FolderTransferTaskState.canResumeItem("REJECTED"), "rejected item can be retried after a new user action");
        check(!FolderTransferTaskState.canResumeItem("COMPLETED"), "completed item is not automatically queued");
        check(!FolderTransferTaskState.canResumeItem("SKIPPED"), "safely skipped item is not queued");
    }

    private static void testFolderTaskSkipsOnlyUnchangedCompletedItems() {
        check(FolderTransferTaskState.canSkipCompletedItem("COMPLETED", 1700000000000L, 1700000000000L),
                "completed item with unchanged provider timestamp can be skipped");
    }

    private static void testFolderTaskChangedItemIsNotSkipped() {
        check(!FolderTransferTaskState.canSkipCompletedItem("COMPLETED", 1700000000000L, 1700000001000L),
                "completed item with changed provider timestamp is revalidated");
    }

    private static void testFolderTaskWithoutTimestampIsNotSkipped() {
        check(!FolderTransferTaskState.canSkipCompletedItem("COMPLETED", 0L, 0L),
                "provider without modification time cannot silently skip completed content");
        check(!FolderTransferTaskState.canSkipCompletedItem("COMPLETED", 1700000000000L, 0L),
                "missing current modification time disables completed-item skipping");
    }

    private static void testFolderTaskSuccessfulTerminalItems() {
        check(FolderTransferTaskState.isSuccessfulTerminalItem("COMPLETED"),
                "completed file is a successful terminal item");
        check(FolderTransferTaskState.isSuccessfulTerminalItem("SKIPPED"),
                "safely skipped file is a successful terminal item");
        check(!FolderTransferTaskState.isSuccessfulTerminalItem("REJECTED"),
                "rejected file does not make a folder task complete");
        check(!FolderTransferTaskState.isSuccessfulTerminalItem("INTERRUPTED"),
                "interrupted file does not make a folder task complete");
    }

    private static void testFolderTaskRunOutcomePriority() {
        check("COMPLETED".equals(FolderTransferTaskState.taskStatusAfterRun(true, true, true)),
                "complete task remains completed even if lifecycle flags are set late");
        check("PAUSED".equals(FolderTransferTaskState.taskStatusAfterRun(false, true, false)),
                "background interruption persists task as paused");
        check("CANCELLED".equals(FolderTransferTaskState.taskStatusAfterRun(false, false, true)),
                "explicit user cancellation is distinct from pause");
        check("PARTIAL".equals(FolderTransferTaskState.taskStatusAfterRun(false, false, false)),
                "ordinary incomplete run persists as partial");
    }

    private static void testFolderTaskInterruptionClassification() {
        check("INTERRUPTED".equals(FolderTransferTaskState.itemStatusAfterInterruption(true, false)),
                "background lifecycle interruption preserves item for resume");
        check("CANCELLED".equals(FolderTransferTaskState.itemStatusAfterInterruption(false, true)),
                "explicit cancel is recorded separately");
        check("FAILED".equals(FolderTransferTaskState.itemStatusAfterInterruption(false, false)),
                "transport failure is recorded as failed");
    }

    private static void testFolderDirectoryManifestRejectsUnsafeAndDuplicatePaths() {
        String[] invalid = {"../escape", "/absolute", "A//B", "A/./B", "A/../B"};
        for (String path : invalid) {
            boolean rejected = false;
            try { new FolderDirectoryManifest(Arrays.asList(path)); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "directory manifest rejects unsafe path: " + path);
        }
        boolean duplicateRejected = false;
        try { new FolderDirectoryManifest(Arrays.asList("Photos/Empty", "photos/empty")); }
        catch (IllegalArgumentException expected) {
            duplicateRejected = "DIRECTORY_MANIFEST_DUPLICATE_PATH".equals(expected.getMessage());
        }
        check(duplicateRejected, "case-insensitive duplicate directory paths are rejected");
    }

    private static void testFolderDirectoryManifestEnforcesBounds() {
        java.util.List<String> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i <= FolderDirectoryManifest.MAX_DIRECTORIES; i++) tooMany.add("dir-" + i);
        boolean countRejected = false;
        try { new FolderDirectoryManifest(tooMany); }
        catch (IllegalArgumentException expected) {
            countRejected = "DIRECTORY_MANIFEST_TOO_MANY".equals(expected.getMessage());
        }
        check(countRejected, "directory manifest count is bounded");

        java.util.List<String> tooLarge = new java.util.ArrayList<>();
        for (int i = 0; i < 35; i++) {
            String first = ("d" + i + "x".repeat(158));
            String segment = "x".repeat(160);
            tooLarge.add(first + "/" + segment + "/" + segment + "/" + segment + "/" + segment + "/" + segment);
        }
        boolean sizeRejected = false;
        try { new FolderDirectoryManifest(tooLarge); }
        catch (IllegalArgumentException expected) {
            sizeRejected = "DIRECTORY_MANIFEST_TOO_LARGE".equals(expected.getMessage());
        }
        check(sizeRejected, "directory manifest aggregate path length is bounded");
    }

    private static void testFolderDirectoryManifestProtocolRoundTrip() throws Exception {
        FolderDirectoryManifest manifest = new FolderDirectoryManifest(Arrays.asList("Projects/Empty", "Archive"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TransferProtocol.writeFolderDirectoryManifest(new DataOutputStream(bytes), manifest);
        DataInputStream header = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        check(header.readInt() == TransferProtocol.MAGIC, "directory manifest shares protocol magic");
        check(header.readUnsignedShort() == TransferProtocol.FOLDER_MANIFEST_VERSION,
                "directory manifest uses V3 control frame");
        check(header.readUnsignedByte() == 10, "directory manifest uses dedicated control frame type");
        TransferProtocol.IncomingFrame frame = TransferProtocol.readIncomingFrame(
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check(frame.isDirectoryManifest(), "incoming frame identifies directory manifest");
        check(frame.request == null, "directory manifest does not masquerade as a file request");
        check(frame.directoryManifest.size() == 2, "directory manifest frame preserves all paths");
        check(frame.directoryManifest.paths().get(0).equals("Archive"),
                "decoded manifest preserves deterministic parent-first order");
    }

    private static void testFolderDirectoryManifestDecisionRoundTrip() throws Exception {
        ByteArrayOutputStream acceptedBytes = new ByteArrayOutputStream();
        TransferProtocol.writeFolderDirectoryManifestResult(new DataOutputStream(acceptedBytes), true, 2, "OK");
        TransferProtocol.Decision accepted = TransferProtocol.readFolderDirectoryManifestResult(
                new DataInputStream(new ByteArrayInputStream(acceptedBytes.toByteArray())));
        check(accepted.accepted && "OK".equals(accepted.reason) && accepted.resumeOffset == 2,
                "directory manifest approval returns the completed directory count");

        ByteArrayOutputStream rejectedBytes = new ByteArrayOutputStream();
        TransferProtocol.writeFolderDirectoryManifestResult(new DataOutputStream(rejectedBytes), false, 0, "DECLINED");
        TransferProtocol.Decision rejected = TransferProtocol.readFolderDirectoryManifestResult(
                new DataInputStream(new ByteArrayInputStream(rejectedBytes.toByteArray())));
        check(!rejected.accepted && "DECLINED".equals(rejected.reason) && rejected.resumeOffset == 0,
                "directory manifest rejection result round-trips with zero completed directories");
    }

    private static void testLegacyDestinationWriterRejectsDirectoryManifest() throws Exception {
        IncomingTransferSession.DestinationWriter legacy = (staged, name, mime, token) -> {};
        boolean rejected = false;
        try {
            legacy.createDirectories(new FolderDirectoryManifest(Arrays.asList("Empty/Subfolder")),
                    new CancellationToken());
        } catch (IOException expected) {
            rejected = "DESTINATION_DIRECTORY_MANIFEST_NOT_SUPPORTED".equals(expected.getMessage());
        }
        check(rejected, "legacy destination writers fail closed for directory manifests");
    }

    private static void testProtocolV1RequestCompatibility() throws Exception {
        TransferRequest request = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "ordinary.txt", "text/plain", 12);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TransferProtocol.writeRequest(new DataOutputStream(bytes), request);
        DataInputStream header = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        check(header.readInt() == TransferProtocol.MAGIC, "legacy request magic unchanged");
        check(header.readUnsignedShort() == TransferProtocol.VERSION, "single-file request still uses V1");
        check(header.readUnsignedByte() == 1, "legacy request frame type unchanged");
        TransferRequest decoded = TransferProtocol.readRequest(
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check(decoded.relativePath.isEmpty(), "V1 request decodes with an empty relative path");
        check("ordinary.txt".equals(decoded.fileName), "V1 filename remains unchanged");
    }

    private static void testProtocolV2FolderRequestRoundTrip() throws Exception {
        TransferRequest request = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "image.jpg", "image/jpeg", 128, "Photos/2026/Trips");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TransferProtocol.writeRequest(new DataOutputStream(bytes), request);
        DataInputStream header = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        header.readInt();
        check(header.readUnsignedShort() == TransferProtocol.FOLDER_PATH_VERSION,
                "folder request uses V2 protocol frame");
        TransferRequest decoded = TransferProtocol.readRequest(
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check("Photos/2026/Trips".equals(decoded.relativePath), "V2 request preserves relative directory path");
        check("image.jpg".equals(decoded.fileName), "V2 request preserves original leaf filename");
        check("Photos/2026/Trips/image.jpg".equals(decoded.displayPath()),
                "V2 request exposes the complete relative display path");
    }

    private static void testFolderPathReachesDestinationWriter() throws Exception {
        byte[] payload = "nested folder payload".getBytes("UTF-8");
        TransferRequest request = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "image.jpg", "image/jpeg", payload.length, "Photos/2026");
        PipedInputStream receiverInput = new PipedInputStream(64 * 1024);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(64 * 1024);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        File root = Files.createTempDirectory("filemind-folder-restore").toFile();
        String[] receivedPath = {null};
        Throwable[] receiverError = {null};
        Thread receiver = new Thread(() -> {
            try {
                IncomingTransferSession session = new IncomingTransferSession(new File(root, "staging"), 0);
                session.receive(new DataInputStream(receiverInput), new DataOutputStream(receiverOutput),
                        (r, offset, token) -> true,
                        new IncomingTransferSession.DestinationWriter() {
                            @Override public void saveVerifiedFile(File staged, String name, String mime,
                                                                   CancellationToken token) throws IOException {
                                throw new IOException("PATH_AWARE_WRITER_OVERLOAD_REQUIRED");
                            }
                            @Override public void saveVerifiedFile(File staged, String name, String mime,
                                                                   CancellationToken token, String relativePath) throws IOException {
                                receivedPath[0] = relativePath;
                                Files.copy(staged.toPath(), new File(root, name).toPath());
                            }
                        }, new CancellationToken(), null);
            } catch (Throwable t) { receiverError[0] = t; }
        }, "filemind-folder-restore-test");
        receiver.start();
        new OutgoingTransferSession().send(request, () -> new ByteArrayInputStream(payload),
                new DataInputStream(senderInput), new DataOutputStream(senderOutput),
                new CancellationToken(), null);
        senderOutput.close();
        receiver.join(5000);
        check(!receiver.isAlive(), "folder path receiver session completes");
        if (receiverError[0] != null) throw new AssertionError("folder path receiver failed", receiverError[0]);
        check("Photos/2026".equals(receivedPath[0]), "validated relative path reaches destination writer");
        check(Arrays.equals(payload, Files.readAllBytes(new File(root, "image.jpg").toPath())),
                "folder transfer payload is saved unchanged");
    }

    private static void testFolderPathMismatchDoesNotReusePartial() throws Exception {
        File staging = Files.createTempDirectory("filemind-folder-resume-path").toFile();
        String id = java.util.UUID.randomUUID().toString();
        TransferRequest request = new TransferRequest(id, "image.jpg", "image/jpeg", 10, "Photos/New");
        File part = new File(staging, id + ".part");
        File sidecar = new File(staging, id + ".properties");
        Files.write(part.toPath(), new byte[]{1, 2, 3});
        java.util.Properties properties = new java.util.Properties();
        properties.setProperty("id", id);
        properties.setProperty("size", "10");
        properties.setProperty("name", "image.jpg");
        properties.setProperty("mime", "image/jpeg");
        properties.setProperty("path", "Photos/Old");
        try (FileOutputStream out = new FileOutputStream(sidecar)) {
            properties.store(out, "test old folder path");
        }
        long[] offeredOffset = {-1};
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        IncomingTransferSession session = new IncomingTransferSession(staging, 0);
        IncomingTransferSession.Outcome outcome = session.receive(request,
                new DataInputStream(new ByteArrayInputStream(new byte[0])),
                new DataOutputStream(response),
                (r, offset, token) -> { offeredOffset[0] = offset; return false; },
                (staged, name, mime, token) -> {}, new CancellationToken(), null);
        check(outcome == IncomingTransferSession.Outcome.REJECTED, "resume-path mismatch test is rejected cleanly");
        check(offeredOffset[0] == 0, "partial data from a different relative path is never offered for resume");
        check(part.isFile(), "a declined mismatched partial is retained until normal expiry or explicit cleanup");
    }

    private static void testLegacyDestinationWriterRejectsFolderPaths() throws Exception {
        IncomingTransferSession.DestinationWriter legacy = (staged, name, mime, token) -> {};
        boolean rejected = false;
        try {
            legacy.saveVerifiedFile(new File("unused"), "image.jpg", "image/jpeg",
                    new CancellationToken(), "Photos/2026");
        } catch (IOException expected) {
            rejected = "DESTINATION_PATH_NOT_SUPPORTED".equals(expected.getMessage());
        }
        check(rejected, "legacy destination writers fail closed instead of silently flattening folder paths");
    }

    private static void testSenderHonorsCancellationBeforeRequest() throws Exception {
        byte[] payload = "must not be opened".getBytes("UTF-8");
        TransferRequest request = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "cancelled-before-connect.txt", "text/plain", payload.length);
        CancellationToken token = new CancellationToken();
        token.cancel();
        AtomicInteger sourceOpens = new AtomicInteger();
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        boolean cancelled = false;
        try {
            new OutgoingTransferSession().send(request, () -> {
                sourceOpens.incrementAndGet();
                return new ByteArrayInputStream(payload);
            }, new DataInputStream(new ByteArrayInputStream(new byte[0])),
                    new DataOutputStream(sent), token, null);
        } catch (CancellationToken.TransferCancelledException expected) {
            cancelled = true;
        }
        check(cancelled, "pre-connect cancellation stops sender");
        check(sent.size() == 0, "cancelled sender sends no request frame");
        check(sourceOpens.get() == 0, "cancelled sender never opens source bytes");
    }

    private static void testMultipleFileSessionsShareConnection() throws Exception {
        byte[] firstBytes = "first batch payload".getBytes("UTF-8");
        byte[] secondBytes = "second batch payload".getBytes("UTF-8");
        TransferMetadata first = TransferMetadata.create("first-batch.txt", "text/plain",
                firstBytes.length, sha256(firstBytes));
        TransferMetadata second = TransferMetadata.create("second-batch.txt", "text/plain",
                secondBytes.length, sha256(secondBytes));
        PipedInputStream receiverInput = new PipedInputStream(64 * 1024);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(64 * 1024);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        File root = Files.createTempDirectory("filemind-batch-same-socket").toFile();
        AtomicInteger approvals = new AtomicInteger();
        java.util.List<IncomingTransferSession.Outcome> outcomes =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try {
                IncomingTransferSession session = new IncomingTransferSession(new File(root, "staging"), 0);
                DataInputStream in = new DataInputStream(receiverInput);
                DataOutputStream out = new DataOutputStream(receiverOutput);
                for (int i = 0; i < 2; i++) {
                    outcomes.add(session.receive(in, out, (request, offset, token) -> {
                        approvals.incrementAndGet();
                        return true;
                    }, (staged, name, mime, token) ->
                            Files.copy(staged.toPath(), new File(root, name).toPath()),
                            new CancellationToken(), null));
                }
            } catch (Throwable t) { receiverError[0] = t; }
        }, "filemind-batch-same-socket");
        receiver.start();
        DataInputStream in = new DataInputStream(senderInput);
        DataOutputStream out = new DataOutputStream(senderOutput);
        OutgoingTransferSession sender = new OutgoingTransferSession();
        sender.send(new ByteArrayInputStream(firstBytes), in, out, first, new CancellationToken(), null);
        sender.send(new ByteArrayInputStream(secondBytes), in, out, second, new CancellationToken(), null);
        senderOutput.close();
        receiver.join(5000);
        check(!receiver.isAlive(), "two file sessions finish on one connection");
        if (receiverError[0] != null) throw new AssertionError("batch receiver failed", receiverError[0]);
        check(approvals.get() == 2, "each file session requires a separate approval");
        check(outcomes.size() == 2 && outcomes.get(0) == IncomingTransferSession.Outcome.COMPLETED
                && outcomes.get(1) == IncomingTransferSession.Outcome.COMPLETED,
                "both sequential file sessions complete");
        check(Arrays.equals(firstBytes, Files.readAllBytes(new File(root, "first-batch.txt").toPath())),
                "first file saved exactly");
        check(Arrays.equals(secondBytes, Files.readAllBytes(new File(root, "second-batch.txt").toPath())),
                "second file saved exactly");
    }

    private static void testRejectedBatchItemDoesNotBlockNextSession() throws Exception {
        byte[] firstBytes = "declined payload".getBytes("UTF-8");
        byte[] secondBytes = "accepted payload".getBytes("UTF-8");
        TransferMetadata first = TransferMetadata.create("declined.txt", "text/plain",
                firstBytes.length, sha256(firstBytes));
        TransferMetadata second = TransferMetadata.create("accepted.txt", "text/plain",
                secondBytes.length, sha256(secondBytes));
        PipedInputStream receiverInput = new PipedInputStream(64 * 1024);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(64 * 1024);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        File root = Files.createTempDirectory("filemind-batch-reject").toFile();
        AtomicInteger approvals = new AtomicInteger();
        java.util.List<IncomingTransferSession.Outcome> outcomes =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try {
                IncomingTransferSession session = new IncomingTransferSession(new File(root, "staging"), 0);
                DataInputStream in = new DataInputStream(receiverInput);
                DataOutputStream out = new DataOutputStream(receiverOutput);
                for (int i = 0; i < 2; i++) {
                    outcomes.add(session.receive(in, out, (request, offset, token) ->
                            approvals.incrementAndGet() > 1,
                            (staged, name, mime, token) ->
                                    Files.copy(staged.toPath(), new File(root, name).toPath()),
                            new CancellationToken(), null));
                }
            } catch (Throwable t) { receiverError[0] = t; }
        }, "filemind-batch-reject");
        receiver.start();
        DataInputStream in = new DataInputStream(senderInput);
        DataOutputStream out = new DataOutputStream(senderOutput);
        OutgoingTransferSession sender = new OutgoingTransferSession();
        boolean firstRejected = false;
        try {
            sender.send(new ByteArrayInputStream(firstBytes), in, out, first, new CancellationToken(), null);
        } catch (OutgoingTransferSession.TransferRejectedException expected) {
            firstRejected = true;
        }
        sender.send(new ByteArrayInputStream(secondBytes), in, out, second, new CancellationToken(), null);
        senderOutput.close();
        receiver.join(5000);
        check(firstRejected, "first batch item is rejected by receiver");
        check(!receiver.isAlive(), "receiver remains available for next item after rejection");
        if (receiverError[0] != null) throw new AssertionError("batch rejection receiver failed", receiverError[0]);
        check(approvals.get() == 2, "receiver asks for consent again on next file");
        check(outcomes.size() == 2 && outcomes.get(0) == IncomingTransferSession.Outcome.REJECTED
                && outcomes.get(1) == IncomingTransferSession.Outcome.COMPLETED,
                "rejected file does not block later file");
        check(!new File(root, "declined.txt").exists(), "rejected file is never saved");
        check(Arrays.equals(secondBytes, Files.readAllBytes(new File(root, "accepted.txt").toPath())),
                "later approved file is saved exactly");
    }

    private static void testMetadataSanitization() {
        String clean = TransferMetadata.sanitizeFileName("../../private\\secret.txt");
        check(!clean.contains("/") && !clean.contains("\\") && !clean.startsWith("."), "filename sanitized");
        String spoof = "invoice" + ((char) 0x202E) + "gpj.exe";
        check(!TransferMetadata.sanitizeFileName(spoof).contains(String.valueOf((char) 0x202E)),
                "Unicode bidi override removed from filename");
        String controls = "name" + ((char) 0x061C) + ((char) 0x200E) + ((char) 0x200F)
                + ((char) 0x2066) + ((char) 0x2069) + ".txt";
        String safe = TransferMetadata.sanitizeFileName(controls);
        check(!safe.contains(String.valueOf((char) 0x061C))
                        && !safe.contains(String.valueOf((char) 0x200E))
                        && !safe.contains(String.valueOf((char) 0x200F))
                        && !safe.contains(String.valueOf((char) 0x2066))
                        && !safe.contains(String.valueOf((char) 0x2069)),
                "Unicode bidi marks and isolates removed from filename");
    }


    private static void testResumeSidecarRetainedForActivePartial() throws Exception {
        File staging = Files.createTempDirectory("filemind-active-partial").toFile();
        String id = java.util.UUID.randomUUID().toString();
        File part = new File(staging, id + ".part");
        File sidecar = new File(staging, id + ".properties");
        Files.write(part.toPath(), new byte[]{1, 2, 3});
        Files.write(sidecar.toPath(), new byte[]{4, 5, 6});
        long old = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000;
        check(sidecar.setLastModified(old), "sidecar timestamp set to old");
        check(part.setLastModified(System.currentTimeMillis()), "active partial timestamp refreshed");
        new IncomingTransferSession(staging, 0);
        check(part.isFile() && sidecar.isFile(),
                "active partial retains old sidecar for next resume");
    }

    private static void testExpiredPartialsArePruned() throws Exception {
        File staging = Files.createTempDirectory("filemind-expired-partial").toFile();
        String id = java.util.UUID.randomUUID().toString();
        File part = new File(staging, id + ".part");
        File sidecar = new File(staging, id + ".properties");
        File orphan = new File(staging, java.util.UUID.randomUUID() + ".properties");
        Files.write(part.toPath(), new byte[]{1});
        Files.write(sidecar.toPath(), new byte[]{2});
        Files.write(orphan.toPath(), new byte[]{3});
        long old = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000;
        part.setLastModified(old); sidecar.setLastModified(old); orphan.setLastModified(old);
        new IncomingTransferSession(staging, 0);
        check(!part.exists() && !sidecar.exists(), "expired partial and matching sidecar pruned");
        check(!orphan.exists(), "expired orphan sidecar pruned");
    }


    private static void testDigestHonorsCancellation() throws Exception {
        CancellationToken token = new CancellationToken();
        byte[] payload = new byte[256 * 1024];
        InputStream source = new FilterInputStream(new ByteArrayInputStream(payload)) {
            private boolean cancelled;
            @Override public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0 && !cancelled) { cancelled = true; token.cancel(); }
                return n;
            }
        };
        boolean stopped = false;
        try { TransferDigest.sha256(source, token); }
        catch (CancellationToken.TransferCancelledException expected) { stopped = true; }
        check(stopped, "SHA-256 hashing observes cancellation");
    }



    private static void testDigestHonorsThreadInterruption() throws Exception {
        final boolean[] stopped = {false};
        final boolean[] interruptPreserved = {false};
        Thread.currentThread().interrupt();
        try {
            TransferDigest.sha256(new ByteArrayInputStream(new byte[32]), null);
        } catch (InterruptedIOException expected) {
            stopped[0] = "TRANSFER_INTERRUPTED".equals(expected.getMessage());
        } finally {
            interruptPreserved[0] = Thread.currentThread().isInterrupted();
            Thread.interrupted(); // Keep the test runner thread clean for subsequent tests.
        }
        check(stopped[0], "digest aborts promptly when its worker is interrupted");
        check(interruptPreserved[0], "digest does not clear the worker interrupt flag");
    }

    private static void testReceiverPreservesPartialWhenWorkerInterruptedAfterFinalAck() throws Exception {
        byte[] payload = new byte[96 * 1024 + 13];
        new Random(515).nextBytes(payload);
        TransferMetadata metadata = TransferMetadata.create("background-pause.bin",
                "application/octet-stream", payload.length, sha256(payload));
        PipedInputStream receiverIn = new PipedInputStream(64 * 1024);
        PipedOutputStream senderOut = new PipedOutputStream(receiverIn);
        PipedInputStream senderIn = new PipedInputStream(64 * 1024);
        PipedOutputStream receiverOut = new PipedOutputStream(senderIn);
        File staging = Files.createTempDirectory("filemind-background-pause").toFile();
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try {
                new IncomingTransferSession(staging, 0).receive(new DataInputStream(receiverIn),
                        new DataOutputStream(receiverOut), (r, off, t) -> true,
                        (f, n, m, t) -> { throw new AssertionError("interrupted receiver must not save"); },
                        new CancellationToken(), (done, total) -> {
                            if (done == total && total > 0) Thread.currentThread().interrupt();
                        });
            } catch (Throwable t) {
                receiverError[0] = t;
            } finally {
                try { receiverOut.close(); } catch (IOException ignored) {}
                try { receiverIn.close(); } catch (IOException ignored) {}
            }
        }, "filemind-test-background-pause");
        receiver.start();

        boolean senderStopped = false;
        try {
            new OutgoingTransferSession().send(new ByteArrayInputStream(payload),
                    new DataInputStream(senderIn), new DataOutputStream(senderOut),
                    metadata, new CancellationToken(), null);
        } catch (IOException expected) {
            senderStopped = true; // Receiver intentionally exits without final RESULT.
        } finally {
            senderOut.close();
            senderIn.close();
        }
        receiver.join(5000);
        check(!receiver.isAlive(), "interrupted receiver worker terminates");
        check(senderStopped, "sender observes the foreground receiver leaving");
        check(receiverError[0] instanceof InterruptedIOException,
                "receiver reports a non-destructive worker interruption");
        File part = new File(staging, metadata.transferId + ".part");
        File sidecar = new File(staging, metadata.transferId + ".properties");
        check(part.isFile() && part.length() == payload.length,
                "fully acknowledged data remains staged after background interruption");
        check(sidecar.isFile(), "resume metadata remains available after background interruption");
    }

    private static void testDigestRejectsAdvertisedLengthMismatch() throws Exception {
        byte[] payload = new byte[64];
        boolean shortRejected = false;
        try { TransferDigest.sha256(new ByteArrayInputStream(payload), null, payload.length + 1L); }
        catch (IOException expected) { shortRejected = "SOURCE_SIZE_MISMATCH".equals(expected.getMessage()); }
        check(shortRejected, "source shorter than advertised size rejected");
        boolean longRejected = false;
        try { TransferDigest.sha256(new ByteArrayInputStream(payload), null, payload.length - 1L); }
        catch (IOException expected) { longRejected = "SOURCE_SIZE_MISMATCH".equals(expected.getMessage()); }
        check(longRejected, "source longer than advertised size rejected");
        check(TransferDigest.sha256(new ByteArrayInputStream(payload), null, payload.length).equals(sha256(payload)),
                "exact source length accepted");
    }

    private static void testSenderRejectsSourceSizeMismatchBeforeHashFrame() throws Exception {
        byte[] payload = new byte[257];
        TransferRequest offer = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "size-mismatch.bin", "application/octet-stream", payload.length + 1L);
        PipedInputStream receiverInput = new PipedInputStream(8192);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(8192);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        AtomicInteger hashFrames = new AtomicInteger();
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try {
                DataInputStream in = new DataInputStream(receiverInput);
                DataOutputStream out = new DataOutputStream(receiverOutput);
                TransferRequest received = TransferProtocol.readRequest(in);
                check(received.sizeBytes == payload.length + 1L, "advertised size received");
                TransferProtocol.writeApproval(out, true, "");
                TransferProtocol.readHash(in);
                hashFrames.incrementAndGet();
            } catch (Throwable t) { receiverError[0] = t; }
        });
        receiver.start();
        boolean mismatchRejected = false;
        try {
            new OutgoingTransferSession().send(offer, () -> new ByteArrayInputStream(payload),
                    new DataInputStream(senderInput), new DataOutputStream(senderOutput), new CancellationToken(), null);
        } catch (IOException expected) {
            mismatchRejected = "SOURCE_SIZE_MISMATCH".equals(expected.getMessage());
        } finally {
            senderOutput.close();
        }
        receiver.join(3000);
        check(mismatchRejected, "sender rejects source size mismatch during digest");
        check(hashFrames.get() == 0, "mismatched source digest is never sent");
        check(receiverError[0] instanceof EOFException, "receiver sees clean end before hash frame");
    }

    private static void testReceiverCancelAfterFinalAckDeletesPartial() throws Exception {
        byte[] payload = new byte[8192]; new Random(101).nextBytes(payload);
        TransferMetadata metadata = TransferMetadata.create("cancel-after-ack.bin",
                "application/octet-stream", payload.length, sha256(payload));
        PipedInputStream receiverIn = new PipedInputStream(32 * 1024);
        PipedOutputStream senderOut = new PipedOutputStream(receiverIn);
        PipedInputStream senderIn = new PipedInputStream(32 * 1024);
        PipedOutputStream receiverOut = new PipedOutputStream(senderIn);
        File staging = Files.createTempDirectory("filemind-cancel-after-ack").toFile();
        CancellationToken token = new CancellationToken();
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try {
                new IncomingTransferSession(staging, 0).receive(new DataInputStream(receiverIn),
                        new DataOutputStream(receiverOut), (r, off, t) -> true,
                        (f, n, m, t) -> { throw new AssertionError("cancelled transfer must not save"); },
                        token, (done, total) -> { if (done == total && total > 0) token.cancel(); });
            } catch (Throwable t) { receiverError[0] = t; }
            finally { try { receiverOut.close(); } catch (IOException ignored) {} }
        });
        receiver.start();
        boolean senderStopped = false;
        try {
            new OutgoingTransferSession().send(new ByteArrayInputStream(payload),
                    new DataInputStream(senderIn), new DataOutputStream(senderOut),
                    metadata, new CancellationToken(), null);
        } catch (IOException expected) { senderStopped = true; }
        receiver.join(5000);
        check(!receiver.isAlive(), "receiver cancel path terminates");
        check(senderStopped, "sender observes receiver cancellation");
        check(receiverError[0] instanceof CancellationToken.TransferCancelledException,
                "receiver reports explicit cancellation");
        check(!new File(staging, metadata.transferId + ".part").exists()
                        && !new File(staging, metadata.transferId + ".properties").exists(),
                "receiver deletes partial and sidecar on cancel after final ACK");
    }

    private static void testStateMachineApprovalGate() {
        TransferStateMachine sm = new TransferStateMachine();
        sm.move(TransferStateMachine.State.CONNECTING);
        sm.move(TransferStateMachine.State.WAITING_FOR_APPROVAL);
        boolean blocked = false;
        try { sm.move(TransferStateMachine.State.TRANSFERRING); }
        catch (IllegalStateException expected) { blocked = true; }
        check(blocked, "cannot transfer before approval");
        sm.move(TransferStateMachine.State.APPROVED);
        sm.move(TransferStateMachine.State.TRANSFERRING);
    }

    private static void testChunkCrcRejectsCorruption() throws Exception {
        byte[] payload = new byte[]{1,2,3,4,5};
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TransferProtocol.writeChunk(new DataOutputStream(bytes), 0, payload, payload.length);
        byte[] encoded = bytes.toByteArray();
        encoded[13] ^= 0x40;
        boolean rejected = false;
        try { TransferProtocol.readChunk(new DataInputStream(new ByteArrayInputStream(encoded))); }
        catch (IOException expected) { rejected = expected.getMessage().contains("CRC"); }
        check(rejected, "CRC mismatch rejected");
    }

    private static void testEndToEndTransferAndSha256() throws Exception {
        byte[] payload = new byte[180_123]; new Random(7).nextBytes(payload);
        String hash = sha256(payload);
        TransferMetadata meta = TransferMetadata.create("sample.bin", "application/octet-stream", payload.length, hash);
        PipedInputStream receiverInput = new PipedInputStream(128 * 1024);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(128 * 1024);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        File root = Files.createTempDirectory("filemind-transfer-test").toFile();
        File destination = new File(root, "saved.bin");
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try {
                new IncomingTransferSession(new File(root, "staging"), 0).receive(
                    new DataInputStream(receiverInput), new DataOutputStream(receiverOutput),
                    (m, offset, token) -> true,
                    (staged, name, mime, token) -> Files.copy(staged.toPath(), destination.toPath()),
                    new CancellationToken(), (done, total) -> {});
            } catch (Throwable t) { receiverError[0] = t; }
        });
        receiver.start();
        new OutgoingTransferSession().send(new ByteArrayInputStream(payload),
                new DataInputStream(senderInput), new DataOutputStream(senderOutput), meta,
                new CancellationToken(), (done, total) -> {});
        receiver.join(10_000);
        check(!receiver.isAlive(), "receiver completed");
        if (receiverError[0] != null) throw new AssertionError("receiver failed", receiverError[0]);
        check(destination.isFile(), "destination created");
        check(Arrays.equals(payload, Files.readAllBytes(destination.toPath())), "file bytes match");
    }

    private static void testRejectSendsNoFileBytes() throws Exception {
        byte[] payload = new byte[1024];
        TransferMetadata meta = TransferMetadata.create("private.txt", "text/plain", payload.length, sha256(payload));
        PipedInputStream receiverInput = new PipedInputStream(8192);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(8192);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        AtomicInteger consumed = new AtomicInteger();
        Thread receiver = new Thread(() -> {
            try {
                TransferRequest request = TransferProtocol.readRequest(new DataInputStream(receiverInput));
                check(request.fileName.equals("private.txt"), "only metadata request received");
                check(receiverInput.available() == 0, "no hash or payload is sent before approval");
                TransferProtocol.writeApproval(new DataOutputStream(receiverOutput), false, "USER_DECLINED");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        receiver.start();
        InputStream counted = new FilterInputStream(new ByteArrayInputStream(payload)) {
            @Override public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len); if (n > 0) consumed.addAndGet(n); return n;
            }
            @Override public int read() throws IOException { int v = super.read(); if (v >= 0) consumed.incrementAndGet(); return v; }
        };
        boolean rejected = false;
        try {
            new OutgoingTransferSession().send(counted, new DataInputStream(senderInput),
                    new DataOutputStream(senderOutput), meta, new CancellationToken(), null);
        } catch (OutgoingTransferSession.TransferRejectedException expected) { rejected = true; }
        receiver.join(3000);
        check(rejected, "sender sees receiver rejection");
        check(consumed.get() == 0, "zero file bytes read before approval");
    }



    private static void testRejectedOfferNeverOpensSource() throws Exception {
        TransferRequest offer = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "metadata-only.txt", "text/plain", 128);
        PipedInputStream receiverInput = new PipedInputStream(8192);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(8192);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        AtomicInteger opened = new AtomicInteger();
        Thread receiver = new Thread(() -> {
            try {
                TransferRequest request = TransferProtocol.readRequest(new DataInputStream(receiverInput));
                check(request.fileName.equals("metadata-only.txt"), "offer metadata delivered");
                check(receiverInput.available() == 0, "no hash or payload before consent");
                TransferProtocol.writeApproval(new DataOutputStream(receiverOutput), false, "USER_DECLINED");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        receiver.start();
        boolean rejected = false;
        try {
            new OutgoingTransferSession().send(offer, () -> {
                opened.incrementAndGet();
                throw new AssertionError("source must not be opened before consent");
            }, new DataInputStream(senderInput), new DataOutputStream(senderOutput), new CancellationToken(), null);
        } catch (OutgoingTransferSession.TransferRejectedException expected) { rejected = true; }
        receiver.join(3000);
        check(rejected, "receiver rejection is propagated");
        check(opened.get() == 0, "source provider is never opened on rejection");
    }


    private static void testApprovedOfferOpensSourceOnlyAfterConsent() throws Exception {
        byte[] payload = new byte[77_777]; new Random(33).nextBytes(payload);
        TransferRequest offer = new TransferRequest(java.util.UUID.randomUUID().toString(),
                "deferred.bin", "application/octet-stream", payload.length);
        PipedInputStream receiverInput = new PipedInputStream(128 * 1024);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(128 * 1024);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        File root = Files.createTempDirectory("filemind-deferred-test").toFile();
        File saved = new File(root, "deferred.bin");
        AtomicInteger opens = new AtomicInteger();
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try { new IncomingTransferSession(new File(root, "staging"), 0).receive(
                    new DataInputStream(receiverInput), new DataOutputStream(receiverOutput),
                    (request, offset, token) -> true,
                    (staged, name, mime, token) -> Files.copy(staged.toPath(), saved.toPath()),
                    new CancellationToken(), null); }
            catch (Throwable t) { receiverError[0] = t; }
        });
        receiver.start();
        new OutgoingTransferSession().send(offer, () -> {
            opens.incrementAndGet();
            return new ByteArrayInputStream(payload);
        }, new DataInputStream(senderInput), new DataOutputStream(senderOutput), new CancellationToken(), null);
        receiver.join(5000);
        check(!receiver.isAlive(), "deferred receiver completes");
        if (receiverError[0] != null) throw new AssertionError("deferred receiver failed", receiverError[0]);
        check(opens.get() == 2, "source opens only after approval for digest and streaming");
        check(Arrays.equals(payload, Files.readAllBytes(saved.toPath())), "deferred path saves exact bytes");
    }

    private static void testInterruptedTransferResumesAtLastAck() throws Exception {
        byte[] payload = new byte[90_000]; new Random(19).nextBytes(payload);
        TransferMetadata meta = TransferMetadata.create("resume.bin", "application/octet-stream", payload.length, sha256(payload));
        File root = Files.createTempDirectory("filemind-resume-test").toFile();
        File staging = new File(root, "staging");
        PipedInputStream receiverIn1 = new PipedInputStream(128 * 1024);
        PipedOutputStream senderOut1 = new PipedOutputStream(receiverIn1);
        PipedInputStream senderIn1 = new PipedInputStream(128 * 1024);
        PipedOutputStream receiverOut1 = new PipedOutputStream(senderIn1);
        Throwable[] firstError = new Throwable[1];
        Thread firstReceiver = new Thread(() -> {
            try { new IncomingTransferSession(staging, 0).receive(new DataInputStream(receiverIn1),
                    new DataOutputStream(receiverOut1), (m, off, token) -> true,
                    (f, n, t, token) -> { throw new AssertionError("must not save incomplete file"); }, new CancellationToken(), null); }
            catch (Throwable t) { firstError[0] = t; }
        });
        firstReceiver.start();
        DataOutputStream out1 = new DataOutputStream(senderOut1);
        DataInputStream in1 = new DataInputStream(senderIn1);
        TransferProtocol.writeRequest(out1, meta);
        TransferProtocol.Decision approval = TransferProtocol.readApproval(in1);
        check(approval.accepted, "first attempt approved");
        TransferProtocol.writeHash(out1, meta.sha256);
        TransferProtocol.Decision firstDecision = TransferProtocol.readResumeDecision(in1, payload.length);
        check(firstDecision.accepted && firstDecision.resumeOffset == 0, "first attempt accepted at zero");
        int firstChunk = TransferProtocol.CHUNK_BYTES;
        TransferProtocol.writeChunk(out1, 0, payload, firstChunk);
        check(TransferProtocol.readAck(in1) == firstChunk, "first chunk acknowledged");
        senderOut1.close(); // Simulate link loss after a durable ACK.
        firstReceiver.join(5000);
        check(!firstReceiver.isAlive(), "interrupted receiver ended");
        check(new File(staging, meta.transferId + ".part").length() == firstChunk, "only acknowledged bytes retained");

        PipedInputStream receiverIn2 = new PipedInputStream(128 * 1024);
        PipedOutputStream senderOut2 = new PipedOutputStream(receiverIn2);
        PipedInputStream senderIn2 = new PipedInputStream(128 * 1024);
        PipedOutputStream receiverOut2 = new PipedOutputStream(senderIn2);
        File saved = new File(root, "resume-saved.bin");
        Throwable[] secondError = new Throwable[1];
        Thread secondReceiver = new Thread(() -> {
            try { new IncomingTransferSession(staging, 0).receive(new DataInputStream(receiverIn2),
                    new DataOutputStream(receiverOut2), (m, off, token) -> true,
                    (f, n, t, token) -> Files.copy(f.toPath(), saved.toPath()), new CancellationToken(), null); }
            catch (Throwable t) { secondError[0] = t; }
        });
        secondReceiver.start();
        new OutgoingTransferSession().send(new ByteArrayInputStream(payload), new DataInputStream(senderIn2),
                new DataOutputStream(senderOut2), meta, new CancellationToken(), null);
        secondReceiver.join(5000);
        check(!secondReceiver.isAlive(), "resumed receiver ended");
        if (secondError[0] != null) throw new AssertionError("resume failed", secondError[0]);
        check(Arrays.equals(payload, Files.readAllBytes(saved.toPath())), "resumed file matches original");
    }

    private static void testCompletedReceiptPreventsDuplicateSave() throws Exception {
        byte[] payload = new byte[48_123];
        new Random(2026).nextBytes(payload);
        String id = java.util.UUID.randomUUID().toString();
        TransferRequest request = new TransferRequest(id, "receipt.bin",
                "application/octet-stream", payload.length, "Exports");
        File root = Files.createTempDirectory("filemind-completed-receipt").toFile();
        File staging = new File(root, "staging");
        AtomicInteger saves = new AtomicInteger();

        runReceiptTransferAttempt(staging, request, payload, saves);
        check(saves.get() == 1, "first approved transfer saves the destination once");
        check(new File(staging, id + ".done").isFile(), "successful transfer writes a compact completion receipt");

        runReceiptTransferAttempt(staging, request, payload, saves);
        check(saves.get() == 1, "retry after a lost final result does not save a duplicate destination");
    }

    private static void testCompletedReceiptDoesNotHideChangedContent() throws Exception {
        byte[] first = new byte[12_345];
        byte[] changed = new byte[12_345];
        new Random(1).nextBytes(first);
        new Random(2).nextBytes(changed);
        String id = java.util.UUID.randomUUID().toString();
        TransferRequest request = new TransferRequest(id, "changed.bin",
                "application/octet-stream", first.length, "Exports");
        File root = Files.createTempDirectory("filemind-receipt-changed").toFile();
        File staging = new File(root, "staging");
        AtomicInteger saves = new AtomicInteger();

        runReceiptTransferAttempt(staging, request, first, saves);
        runReceiptTransferAttempt(staging, request, changed, saves);
        check(saves.get() == 2, "different SHA-256 content invalidates the old completion receipt");
    }

    private static void runReceiptTransferAttempt(File staging, TransferRequest request,
                                                  byte[] payload, AtomicInteger saves) throws Exception {
        PipedInputStream receiverInput = new PipedInputStream(128 * 1024);
        PipedOutputStream senderOutput = new PipedOutputStream(receiverInput);
        PipedInputStream senderInput = new PipedInputStream(128 * 1024);
        PipedOutputStream receiverOutput = new PipedOutputStream(senderInput);
        Throwable[] receiverError = new Throwable[1];
        Thread receiver = new Thread(() -> {
            try {
                new IncomingTransferSession(staging, 0).receive(
                        new DataInputStream(receiverInput), new DataOutputStream(receiverOutput),
                        (incoming, offset, token) -> true,
                        new IncomingTransferSession.DestinationWriter() {
                            @Override public void saveVerifiedFile(File staged, String name, String mime,
                                                                   CancellationToken token) {
                                saves.incrementAndGet();
                            }
                        }, new CancellationToken(), null);
            } catch (Throwable t) {
                receiverError[0] = t;
            } finally {
                try { receiverOutput.close(); } catch (IOException ignored) {}
                try { receiverInput.close(); } catch (IOException ignored) {}
            }
        }, "filemind-completion-receipt-test");
        receiver.start();
        try {
            new OutgoingTransferSession().send(request, () -> new ByteArrayInputStream(payload),
                    new DataInputStream(senderInput), new DataOutputStream(senderOutput),
                    new CancellationToken(), null);
        } finally {
            senderOutput.close();
            senderInput.close();
        }
        receiver.join(5000);
        check(!receiver.isAlive(), "completion receipt receiver attempt terminates");
        if (receiverError[0] != null) throw new AssertionError("completion receipt receiver failed", receiverError[0]);
    }

    private static void testHashMismatchNeverSaves() throws Exception {
        byte[] payload = "actual bytes".getBytes("UTF-8");
        TransferMetadata meta = TransferMetadata.create("tampered.txt", "text/plain", payload.length, sha256("different".getBytes("UTF-8")));
        PipedInputStream receiverIn = new PipedInputStream(8192);
        PipedOutputStream senderOut = new PipedOutputStream(receiverIn);
        PipedInputStream senderIn = new PipedInputStream(8192);
        PipedOutputStream receiverOut = new PipedOutputStream(senderIn);
        File root = Files.createTempDirectory("filemind-hash-test").toFile();
        AtomicInteger saves = new AtomicInteger();
        Thread receiver = new Thread(() -> {
            try { new IncomingTransferSession(root, 0).receive(new DataInputStream(receiverIn), new DataOutputStream(receiverOut),
                    (m, off, token) -> true, (f, n, t, token) -> saves.incrementAndGet(), new CancellationToken(), null); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
        receiver.start();
        boolean failed = false;
        try { new OutgoingTransferSession().send(new ByteArrayInputStream(payload), new DataInputStream(senderIn),
                new DataOutputStream(senderOut), meta, new CancellationToken(), null); }
        catch (IOException expected) { failed = expected.getMessage().contains("FAILED"); }
        receiver.join(5000);
        check(failed, "sender receives checksum failure");
        check(saves.get() == 0, "bad hash never reaches destination writer");
    }


    private static void testCancelFrameIsRecognized() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TransferProtocol.writeCancel(new DataOutputStream(bytes), "USER_CANCELLED");
        boolean cancelled = false;
        try { TransferProtocol.readChunk(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))); }
        catch (TransferProtocol.RemoteCancelledException expected) { cancelled = true; }
        check(cancelled, "explicit cancel frame recognized by receiver");
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder b = new StringBuilder(); for (byte x : hash) b.append(String.format("%02x", x & 0xff));
        return b.toString();
    }
    private static void check(boolean condition, String label) { if (!condition) throw new AssertionError(label); }
}
