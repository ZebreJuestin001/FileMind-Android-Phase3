package com.filemind.nearby.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Objects;
import java.util.Properties;

/** Receiver-side session. No file-data frame is accepted until the consent callback returns true. */
public final class IncomingTransferSession {
    public enum Outcome { REJECTED, STORAGE_INSUFFICIENT, CHECKSUM_FAILED, SAVE_FAILED, COMPLETED }
    public interface ConsentHandler {
        /** Must return only after a real user action; timeout/null must be treated as rejection. */
        boolean awaitExplicitConsent(TransferRequest request, long resumeOffset, CancellationToken cancellation) throws InterruptedException;
    }
    public interface DestinationWriter {
        void saveVerifiedFile(File stagedFile, String fileName, String mimeType, CancellationToken cancellation) throws IOException;

        /** Legacy writers remain source-compatible but must opt in before accepting folder paths. */
        default void saveVerifiedFile(File stagedFile, String fileName, String mimeType,
                                      CancellationToken cancellation, String relativePath) throws IOException {
            if (relativePath != null && !relativePath.isEmpty()) {
                throw new IOException("DESTINATION_PATH_NOT_SUPPORTED");
            }
            saveVerifiedFile(stagedFile, fileName, mimeType, cancellation);
        }

        /** Directory manifests are opt-in; old writers fail closed rather than flattening paths. */
        default int createDirectories(FolderDirectoryManifest manifest,
                                      CancellationToken cancellation) throws IOException {
            if (manifest != null && !manifest.isEmpty()) {
                throw new IOException("DESTINATION_DIRECTORY_MANIFEST_NOT_SUPPORTED");
            }
            return 0;
        }
    }
    public interface ProgressListener { void onProgress(long transferred, long total); }

    private final File stagingDirectory;
    private final long minimumFreeBytes;
    private static final long PARTIAL_TTL_MS = 7L * 24 * 60 * 60 * 1000;

    public IncomingTransferSession(File stagingDirectory, long minimumFreeBytes) throws IOException {
        this.stagingDirectory = Objects.requireNonNull(stagingDirectory);
        this.minimumFreeBytes = Math.max(0, minimumFreeBytes);
        if (!stagingDirectory.exists() && !stagingDirectory.mkdirs()) throw new IOException("CANNOT_CREATE_STAGING_DIR");
        if (!stagingDirectory.isDirectory()) throw new IOException("STAGING_PATH_NOT_DIRECTORY");
        pruneExpiredPartials();
    }

    private void pruneExpiredPartials() {
        File[] files = stagingDirectory.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - PARTIAL_TTL_MS;
        // The partial file's mtime is refreshed as chunks are written. Do not delete its
        // older sidecar while the data is still active, or the next retry would discard it.
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".part") && isExpired(f, cutoff)) {
                safeDelete(f);
                safeDelete(new File(stagingDirectory,
                        f.getName().substring(0, f.getName().length() - 5) + ".properties"));
            }
        }
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            if (name.endsWith(".properties.tmp") && isExpired(f, cutoff)) {
                safeDelete(f);
            } else if (name.endsWith(".properties")) {
                String id = name.substring(0, name.length() - ".properties".length());
                File part = new File(stagingDirectory, id + ".part");
                if (!part.exists() && isExpired(f, cutoff)) safeDelete(f);
            }
        }
    }

    private static boolean isExpired(File file, long cutoff) {
        long modified = file.lastModified();
        return modified > 0 && modified < cutoff;
    }

    public Outcome receive(DataInputStream in, DataOutputStream out, ConsentHandler consent,
                           DestinationWriter destination, CancellationToken cancellation,
                           ProgressListener progress) throws IOException, InterruptedException {
        return receive(TransferProtocol.readRequest(in), in, out, consent, destination, cancellation, progress);
    }

    /** Processes one already-decoded request; callers may repeat this on the same RFCOMM streams. */
    public Outcome receive(TransferRequest request, DataInputStream in, DataOutputStream out,
                           ConsentHandler consent, DestinationWriter destination,
                           CancellationToken cancellation, ProgressListener progress)
            throws IOException, InterruptedException {
        Objects.requireNonNull(request, "request");
        File part = new File(stagingDirectory, request.transferId + ".part");
        File sidecar = new File(stagingDirectory, request.transferId + ".properties");
        long candidateOffset = matchesRequest(sidecar, request) && part.isFile() && part.length() <= request.sizeBytes
                ? part.length() : 0;

        boolean accepted = false;
        try { accepted = consent != null && consent.awaitExplicitConsent(request, candidateOffset, cancellation); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw e; }
        if (cancellation.isCancelled()) {
            safeDelete(part); safeDelete(sidecar);
            throw new CancellationToken.TransferCancelledException();
        }
        if (!accepted) {
            TransferProtocol.writeApproval(out, false, "USER_DECLINED_OR_TIMEOUT");
            return Outcome.REJECTED;
        }
        TransferProtocol.writeApproval(out, true, "");

        // Content fingerprint is exchanged only after the receiver has explicitly approved.
        String suppliedHash;
        try { suppliedHash = TransferProtocol.readHash(in); }
        catch (TransferProtocol.RemoteCancelledException e) { safeDelete(part); safeDelete(sidecar); throw e; }
        catch (IOException e) {
            if (cancellation.isCancelled()) { safeDelete(part); safeDelete(sidecar); throw new CancellationToken.TransferCancelledException(); }
            throw e;
        }
        TransferMetadata metadata = new TransferMetadata(request.transferId, request.fileName,
                request.mimeType, request.sizeBytes, suppliedHash, request.relativePath);
        File completedReceipt = new File(stagingDirectory, request.transferId + ".done");
        if (matchesCompletionReceipt(completedReceipt, metadata)) {
            // The receiver may have saved the destination just before the sender lost the final
            // RESULT frame. After fresh consent and hash exchange, acknowledge the same transfer
            // ID without writing a duplicate destination file.
            safeDelete(part);
            safeDelete(sidecar);
            TransferProtocol.writeResumeDecision(out, true, metadata.sizeBytes, "ALREADY_COMPLETED");
            String declaredHash;
            try { declaredHash = TransferProtocol.readComplete(in); }
            catch (TransferProtocol.RemoteCancelledException e) { throw e; }
            if (!metadata.sha256.equalsIgnoreCase(declaredHash)) {
                TransferProtocol.writeResult(out, false, "SENDER_HASH_MISMATCH");
                return Outcome.CHECKSUM_FAILED;
            }
            checkCancellation(cancellation, part, sidecar);
            TransferProtocol.writeResult(out, true, "ALREADY_COMPLETED");
            return Outcome.COMPLETED;
        }
        if (completedReceipt.exists()) safeDelete(completedReceipt);
        boolean reusable = matches(sidecar, metadata) && part.isFile() && part.length() <= metadata.sizeBytes;
        if (!reusable) { safeDelete(part); safeDelete(sidecar); }
        long offset = reusable ? part.length() : 0;

        long available = stagingDirectory.getUsableSpace();
        long required = Math.max(0, metadata.sizeBytes - offset) + minimumFreeBytes;
        if (available >= 0 && available < required) {
            TransferProtocol.writeResumeDecision(out, false, 0, "STORAGE_INSUFFICIENT");
            return Outcome.STORAGE_INSUFFICIENT;
        }
        writeSidecar(sidecar, metadata);
        TransferProtocol.writeResumeDecision(out, true, offset, "");

        try (RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
            raf.setLength(offset);
            if (progress != null) progress.onProgress(offset, metadata.sizeBytes);
            while (offset < metadata.sizeBytes) {
                cancellation.throwIfCancelled();
                TransferProtocol.Chunk chunk = TransferProtocol.readChunk(in);
                if (chunk.offset != offset) throw new IOException("CHUNK_OFFSET_MISMATCH");
                if (chunk.bytes.length > metadata.sizeBytes - offset) throw new IOException("CHUNK_EXCEEDS_FILE_SIZE");
                raf.seek(offset); raf.write(chunk.bytes);
                raf.getFD().sync(); // ACK only after the accepted prefix is flushed to disk.
                offset += chunk.bytes.length;
                TransferProtocol.writeAck(out, offset);
                if (progress != null) progress.onProgress(offset, metadata.sizeBytes);
            }
        } catch (TransferProtocol.RemoteCancelledException | CancellationToken.TransferCancelledException e) {
            safeDelete(part); safeDelete(sidecar);
            throw e;
        } catch (IOException e) {
            if (cancellation.isCancelled()) {
                safeDelete(part); safeDelete(sidecar);
                throw new CancellationToken.TransferCancelledException();
            }
            // Keep a validated prefix for a later user-approved resume after link loss.
            throw e;
        }

        checkCancellation(cancellation, part, sidecar);
        String declaredHash;
        try { declaredHash = TransferProtocol.readComplete(in); }
        catch (TransferProtocol.RemoteCancelledException e) { safeDelete(part); safeDelete(sidecar); throw e; }
        catch (IOException e) {
            if (cancellation.isCancelled()) { safeDelete(part); safeDelete(sidecar); throw new CancellationToken.TransferCancelledException(); }
            throw e;
        }
        if (!metadata.sha256.equalsIgnoreCase(declaredHash)) {
            safeDelete(part); safeDelete(sidecar);
            TransferProtocol.writeResult(out, false, "SENDER_HASH_MISMATCH");
            return Outcome.CHECKSUM_FAILED;
        }
        final String actualHash;
        try { actualHash = TransferDigest.sha256(part, cancellation); }
        catch (CancellationToken.TransferCancelledException e) {
            safeDelete(part); safeDelete(sidecar); throw e;
        }
        if (!metadata.sha256.equals(actualHash)) {
            safeDelete(part); safeDelete(sidecar);
            TransferProtocol.writeResult(out, false, "SHA256_MISMATCH");
            return Outcome.CHECKSUM_FAILED;
        }
        checkCancellation(cancellation, part, sidecar);
        checkWorkerInterrupted();
        try {
            destination.saveVerifiedFile(part, metadata.fileName, metadata.mimeType,
                    cancellation, metadata.relativePath);
            // A tiny receipt closes the ambiguous-commit window where the receiver saved the
            // file but the sender disconnected before recording the final success response.
            try { writeCompletionReceipt(completedReceipt, metadata); }
            catch (IOException ignored) { /* Successful destination save still takes precedence. */ }
            TransferProtocol.writeResult(out, true, "OK");
            safeDelete(part); safeDelete(sidecar);
            return Outcome.COMPLETED;
        } catch (IOException e) {
            if (cancellation.isCancelled()) {
                safeDelete(part); safeDelete(sidecar);
                throw new CancellationToken.TransferCancelledException();
            }
            // Lifecycle interruption is a pause, not a peer-visible save failure. Do not
            // write a result frame to a socket that is being closed during foreground exit.
            if (e instanceof java.io.InterruptedIOException || Thread.currentThread().isInterrupted()) {
                throw e;
            }
            TransferProtocol.writeResult(out, false, "SAVE_FAILED: " + safeMessage(e));
            return Outcome.SAVE_FAILED;
        }
    }

    private static boolean matchesRequest(File sidecar, TransferRequest request) {
        if (!sidecar.isFile()) return false;
        Properties p = new Properties();
        try (java.io.FileInputStream in = new java.io.FileInputStream(sidecar)) {
            p.load(in);
            return request.transferId.equals(p.getProperty("id"))
                    && Long.toString(request.sizeBytes).equals(p.getProperty("size"))
                    && request.fileName.equals(p.getProperty("name"))
                    && request.relativePath.equals(p.getProperty("path", ""))
                    && (p.getProperty("mime") == null || request.mimeType.equals(p.getProperty("mime")));
        } catch (Exception ignored) { return false; }
    }

    private static boolean matchesCompletionReceipt(File receipt, TransferMetadata metadata) {
        if (!receipt.isFile()) return false;
        Properties p = new Properties();
        try (java.io.FileInputStream in = new java.io.FileInputStream(receipt)) {
            p.load(in);
            return metadata.transferId.equals(p.getProperty("id"))
                    && metadata.sha256.equals(p.getProperty("sha256"))
                    && Long.toString(metadata.sizeBytes).equals(p.getProperty("size"));
        } catch (Exception ignored) { return false; }
    }

    private static void writeCompletionReceipt(File receipt, TransferMetadata metadata) throws IOException {
        Properties p = new Properties();
        p.setProperty("id", metadata.transferId);
        p.setProperty("sha256", metadata.sha256);
        p.setProperty("size", Long.toString(metadata.sizeBytes));
        File temp = new File(receipt.getParentFile(), receipt.getName() + ".tmp");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
            p.store(out, "FileMind completed transfer receipt");
            out.getFD().sync();
        }
        if (!temp.renameTo(receipt)) {
            safeDelete(receipt);
            if (!temp.renameTo(receipt)) throw new IOException("COMPLETION_RECEIPT_COMMIT_FAILED");
        }
    }

    private static boolean matches(File sidecar, TransferMetadata m) {
        if (!sidecar.isFile()) return false;
        Properties p = new Properties();
        try (java.io.FileInputStream in = new java.io.FileInputStream(sidecar)) {
            p.load(in);
            return m.transferId.equals(p.getProperty("id"))
                    && m.sha256.equals(p.getProperty("sha256"))
                    && Long.toString(m.sizeBytes).equals(p.getProperty("size"))
                    && m.fileName.equals(p.getProperty("name"))
                    && m.relativePath.equals(p.getProperty("path", ""))
                    && (p.getProperty("mime") == null || m.mimeType.equals(p.getProperty("mime")));
        } catch (Exception ignored) { return false; }
    }

    private static void writeSidecar(File file, TransferMetadata m) throws IOException {
        Properties p = new Properties();
        p.setProperty("id", m.transferId); p.setProperty("sha256", m.sha256);
        p.setProperty("size", Long.toString(m.sizeBytes)); p.setProperty("name", m.fileName);
        p.setProperty("mime", m.mimeType);
        p.setProperty("path", m.relativePath);
        File temp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
            p.store(out, "FileMind pending transfer");
            out.getFD().sync();
        }
        if (!temp.renameTo(file)) { safeDelete(file); if (!temp.renameTo(file)) throw new IOException("SIDECAR_COMMIT_FAILED"); }
    }

    private static void checkWorkerInterrupted() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("TRANSFER_INTERRUPTED");
        }
    }

    private static void checkCancellation(CancellationToken cancellation, File part, File sidecar) throws IOException {
        if (cancellation.isCancelled()) {
            safeDelete(part);
            safeDelete(sidecar);
            throw new CancellationToken.TransferCancelledException();
        }
    }

    private static void safeDelete(File file) { if (file != null && file.exists()) file.delete(); }
    private static String safeMessage(Exception e) {
        String m = e.getMessage(); return m == null ? e.getClass().getSimpleName() : m.substring(0, Math.min(120, m.length()));
    }
}
