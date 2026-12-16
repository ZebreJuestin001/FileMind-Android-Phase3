package com.filemind.nearby.core;

import java.util.UUID;

/** Pre-consent metadata. relativePath is a bounded path relative to the user-selected folder root. */
public final class TransferRequest {
    public final String transferId;
    public final String fileName;
    public final String mimeType;
    public final long sizeBytes;
    public final String relativePath;

    /** Legacy single-file constructor; emits the original V1 request frame. */
    public TransferRequest(String transferId, String fileName, String mimeType, long sizeBytes) {
        this(transferId, fileName, mimeType, sizeBytes, "");
    }

    public TransferRequest(String transferId, String fileName, String mimeType,
                           long sizeBytes, String relativePath) {
        try { this.transferId = UUID.fromString(transferId).toString(); }
        catch (Exception e) { throw new IllegalArgumentException("transferId must be a UUID", e); }
        this.fileName = TransferMetadata.sanitizeFileName(fileName);
        this.mimeType = mimeType == null ? "application/octet-stream" : mimeType;
        if (this.mimeType.length() > 120 || !this.mimeType.matches("[A-Za-z0-9!#$&^_.+\\-]+/[A-Za-z0-9!#$&^_.+\\-]+")) {
            throw new IllegalArgumentException("Invalid MIME type");
        }
        if (sizeBytes < 0 || sizeBytes > (1L << 50)) throw new IllegalArgumentException("Invalid file size");
        this.sizeBytes = sizeBytes;
        this.relativePath = TransferMetadata.sanitizeRelativePath(relativePath);
    }

    public String displayPath() {
        return relativePath.isEmpty() ? fileName : relativePath + "/" + fileName;
    }
}
