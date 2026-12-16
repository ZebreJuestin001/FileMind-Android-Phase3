package com.filemind.nearby.core;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** Verified transfer metadata; relativePath is always relative to the selected destination root. */
public final class TransferMetadata {
    public static final int MAX_RELATIVE_PATH_DEPTH = 16;
    public static final int MAX_RELATIVE_PATH_LENGTH = 1024;

    public final String transferId;
    public final String fileName;
    public final String mimeType;
    public final long sizeBytes;
    public final String sha256;
    public final String relativePath;

    public TransferMetadata(String transferId, String fileName, String mimeType,
                            long sizeBytes, String sha256) {
        this(transferId, fileName, mimeType, sizeBytes, sha256, "");
    }

    public TransferMetadata(String transferId, String fileName, String mimeType,
                            long sizeBytes, String sha256, String relativePath) {
        this.transferId = requireUuid(transferId);
        this.fileName = sanitizeFileName(fileName);
        this.mimeType = sanitizeMime(mimeType);
        if (sizeBytes < 0) throw new IllegalArgumentException("sizeBytes < 0");
        this.sizeBytes = sizeBytes;
        String digest = Objects.requireNonNull(sha256, "sha256").toLowerCase(Locale.ROOT);
        if (!digest.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid SHA-256");
        this.sha256 = digest;
        this.relativePath = sanitizeRelativePath(relativePath);
    }

    public static TransferMetadata create(String fileName, String mimeType, long sizeBytes, String sha256) {
        return new TransferMetadata(UUID.randomUUID().toString(), fileName, mimeType, sizeBytes, sha256);
    }

    private static String requireUuid(String value) {
        try { return UUID.fromString(value).toString(); }
        catch (Exception e) { throw new IllegalArgumentException("transferId must be a UUID", e); }
    }

    /**
     * Validates a provider-relative directory path. Absolute paths, traversal segments, empty
     * components, drive prefixes, and excessive depth/length are rejected before any disk write.
     */
    public static String sanitizeRelativePath(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String normalized = value.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("RELATIVE_PATH_MUST_NOT_BE_ABSOLUTE");
        }
        String[] parts = normalized.split("/", -1);
        if (parts.length > MAX_RELATIVE_PATH_DEPTH) {
            throw new IllegalArgumentException("RELATIVE_PATH_TOO_DEEP");
        }
        StringBuilder result = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new IllegalArgumentException("RELATIVE_PATH_TRAVERSAL");
            }
            String safe = sanitizeFileName(part);
            if (result.length() > 0) result.append('/');
            result.append(safe);
            if (result.length() > MAX_RELATIVE_PATH_LENGTH) {
                throw new IllegalArgumentException("RELATIVE_PATH_TOO_LONG");
            }
        }
        return result.toString();
    }

    public static String sanitizeFileName(String value) {
        if (value == null) value = "received_file";
        String s = value.replace('\\', '_').replace('/', '_').replace('\u0000', '_').trim();
        s = s.replaceAll("[\\p{Cntrl}]", "_");
        StringBuilder safe = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean bidiControl = c == 0x061C || c == 0x200E || c == 0x200F
                    || (c >= 0x202A && c <= 0x202E)
                    || (c >= 0x2066 && c <= 0x206F);
            safe.append(bidiControl ? '_' : c);
        }
        s = safe.toString();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.isEmpty()) s = "received_file";
        if (s.length() > 180) s = s.substring(0, 180);
        return s;
    }

    private static String sanitizeMime(String value) {
        if (value == null || value.trim().isEmpty()) return "application/octet-stream";
        String s = value.trim();
        if (s.length() > 120 || !s.matches("[A-Za-z0-9!#$&^_.+\\-]+/[A-Za-z0-9!#$&^_.+\\-]+")) {
            return "application/octet-stream";
        }
        return s;
    }
}
