package com.filemind.nearby.core;

import java.util.Objects;
import java.util.UUID;

/** Minimal pre-consent request: deliberately excludes digest, file bytes and source path. */
public final class TransferRequest {
    public final String transferId;
    public final String fileName;
    public final String mimeType;
    public final long sizeBytes;

    public TransferRequest(String transferId, String fileName, String mimeType, long sizeBytes) {
        try { this.transferId = UUID.fromString(transferId).toString(); }
        catch (Exception e) { throw new IllegalArgumentException("transferId must be a UUID", e); }
        this.fileName = TransferMetadata.sanitizeFileName(fileName);
        this.mimeType = mimeType == null ? "application/octet-stream" : mimeType;
        if (this.mimeType.length() > 120 || !this.mimeType.matches("[A-Za-z0-9!#$&^_.+\\-]+/[A-Za-z0-9!#$&^_.+\\-]+")) {
            throw new IllegalArgumentException("Invalid MIME type");
        }
        if (sizeBytes < 0 || sizeBytes > (1L << 50)) throw new IllegalArgumentException("Invalid file size");
        this.sizeBytes = sizeBytes;
    }
}
