package com.filemind.nearby.android;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.filemind.nearby.core.TransferRequest;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/**
 * Holds a user-selected content URI. prepare() reads provider metadata only; file bytes are not
 * opened until OutgoingTransferSession receives an explicit receiver approval.
 */
public final class UriTransferSource {
    private final ContentResolver resolver;
    private final Uri uri;
    private final TransferRequest request;
    private final long lastModifiedMillis;

    private UriTransferSource(ContentResolver resolver, Uri uri, TransferRequest request,
                              long lastModifiedMillis) {
        this.resolver = resolver; this.uri = uri; this.request = request;
        this.lastModifiedMillis = Math.max(0L, lastModifiedMillis);
    }

    /** Builds a source from metadata already returned by a SAF document cursor. */
    public static UriTransferSource prepare(Context context, Uri uri, String displayName,
                                             String mimeType, long sizeBytes) throws IOException {
        return prepare(context, uri, displayName, mimeType, sizeBytes, 0L);
    }

    /** Builds a source from SAF metadata, including an optional provider modification timestamp. */
    public static UriTransferSource prepare(Context context, Uri uri, String displayName,
                                             String mimeType, long sizeBytes,
                                             long lastModifiedMillis) throws IOException {
        if (uri == null) throw new IOException("NO_FILE_SELECTED");
        if (sizeBytes < 0) throw new IOException("FILE_SIZE_UNAVAILABLE: folder provider omitted size metadata");
        ContentResolver resolver = context.getContentResolver();
        String name = displayName == null || displayName.trim().isEmpty()
                ? "shared_file" : displayName;
        String mime = mimeType;
        if (mime == null || mime.trim().isEmpty()) mime = resolver.getType(uri);
        if (!isValidMime(mime)) mime = "application/octet-stream";
        try {
            TransferRequest request = new TransferRequest(UUID.randomUUID().toString(),
                    com.filemind.nearby.core.TransferMetadata.sanitizeFileName(name), mime, sizeBytes);
            return new UriTransferSource(resolver, uri, request, lastModifiedMillis);
        } catch (IllegalArgumentException e) {
            throw new IOException("INVALID_SOURCE_METADATA", e);
        }
    }

    public static UriTransferSource prepare(Context context, Uri uri) throws IOException {
        if (uri == null) throw new IOException("NO_FILE_SELECTED");
        ContentResolver resolver = context.getContentResolver();
        String name = null;
        long size = -1;
        try (Cursor c = resolver.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int nameIndex = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIndex = c.getColumnIndex(OpenableColumns.SIZE);
                if (nameIndex >= 0) name = c.getString(nameIndex);
                if (sizeIndex >= 0 && !c.isNull(sizeIndex)) size = c.getLong(sizeIndex);
            }
        } catch (SecurityException e) { throw new IOException("SOURCE_PERMISSION_REVOKED", e); }
        if (name == null || name.trim().isEmpty()) {
            String last = uri.getLastPathSegment(); name = last == null ? "shared_file" : last;
        }
        if (size < 0) {
            try (AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r")) {
                if (afd != null) size = afd.getLength();
            } catch (Exception ignored) { /* Some cloud providers do not expose a descriptor length. */ }
        }
        if (size < 0) throw new IOException("FILE_SIZE_UNAVAILABLE: provider did not expose file size without reading content");
        String mime = resolver.getType(uri);
        if (!isValidMime(mime)) mime = "application/octet-stream";
        TransferRequest request = new TransferRequest(UUID.randomUUID().toString(),
                com.filemind.nearby.core.TransferMetadata.sanitizeFileName(name), mime, size);
        return new UriTransferSource(resolver, uri, request, 0L);
    }

    private static boolean isValidMime(String mime) {
        return mime != null && mime.length() <= 120
                && mime.matches("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+");
    }

    public TransferRequest request() { return request; }
    public long lastModifiedMillis() { return lastModifiedMillis; }

    public UriTransferSource withTransferId(String transferId) {
        return new UriTransferSource(resolver, uri, new TransferRequest(transferId,
                request.fileName, request.mimeType, request.sizeBytes, request.relativePath), lastModifiedMillis);
    }

    public UriTransferSource withFileName(String fileName) {
        return new UriTransferSource(resolver, uri, new TransferRequest(request.transferId,
                fileName, request.mimeType, request.sizeBytes, request.relativePath), lastModifiedMillis);
    }

    public UriTransferSource withRelativePath(String relativePath) {
        return new UriTransferSource(resolver, uri, new TransferRequest(request.transferId,
                request.fileName, request.mimeType, request.sizeBytes, relativePath), lastModifiedMillis);
    }

    public InputStream openAgain() throws IOException {
        try {
            InputStream in = resolver.openInputStream(uri);
            if (in == null) throw new IOException("SOURCE_UNAVAILABLE");
            return in;
        } catch (SecurityException e) { throw new IOException("SOURCE_PERMISSION_REVOKED", e); }
    }
}
