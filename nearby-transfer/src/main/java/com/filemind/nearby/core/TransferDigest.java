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
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024]; int n;
            while (true) {
                if (cancellation != null) cancellation.throwIfCancelled();
                n = in.read(buffer);
                if (n == -1) break;
                if (cancellation != null) cancellation.throwIfCancelled();
                if (n > 0) digest.update(buffer, 0, n);
            }
            if (cancellation != null) cancellation.throwIfCancelled();
            byte[] bytes = digest.digest(); StringBuilder out = new StringBuilder(64);
            for (byte b : bytes) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (NoSuchAlgorithmException e) { throw new AssertionError("SHA-256 unavailable", e); }
    }
}
