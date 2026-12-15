package com.filemind.nearby.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class TransferDigest {
    private TransferDigest() {}
    public static String sha256(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) { return sha256(in, null); }
    }
    public static String sha256(File file, CancellationToken cancellation) throws IOException {
        try (InputStream in = new FileInputStream(file)) { return sha256(in, cancellation); }
    }
    public static String sha256(InputStream in) throws IOException { return sha256(in, null); }
    public static String sha256(InputStream in, CancellationToken cancellation) throws IOException {
        return sha256(in, cancellation, -1L);
    }

    /**
     * Hashes a stream and optionally enforces the length advertised by the document provider.
     * A mismatch fails before the digest is sent to the receiver or any chunks are transmitted.
     */
    public static String sha256(InputStream in, CancellationToken cancellation, long expectedLength) throws IOException {
        if (expectedLength < -1L) throw new IllegalArgumentException("expectedLength must be -1 or non-negative");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int n;
            while (true) {
                throwIfWorkerInterrupted();
                if (cancellation != null) cancellation.throwIfCancelled();
                n = in.read(buffer);
                throwIfWorkerInterrupted();
                if (n == -1) break;
                if (cancellation != null) cancellation.throwIfCancelled();
                if (n > 0) {
                    if (expectedLength >= 0 && n > expectedLength - total) {
                        throw new IOException("SOURCE_SIZE_MISMATCH");
                    }
                    total += n;
                    digest.update(buffer, 0, n);
                }
            }
            if (expectedLength >= 0 && total != expectedLength) throw new IOException("SOURCE_SIZE_MISMATCH");
            throwIfWorkerInterrupted();
            if (cancellation != null) cancellation.throwIfCancelled();
            byte[] bytes = digest.digest();
            StringBuilder out = new StringBuilder(64);
            for (byte b : bytes) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (NoSuchAlgorithmException e) { throw new AssertionError("SHA-256 unavailable", e); }
    }

    /** Worker shutdown is an interruption, not an explicit user cancel: preserve resumable data. */
    private static void throwIfWorkerInterrupted() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("TRANSFER_INTERRUPTED");
        }
    }
}
