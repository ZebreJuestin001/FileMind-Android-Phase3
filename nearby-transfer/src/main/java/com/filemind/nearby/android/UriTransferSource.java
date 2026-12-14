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

    private UriTransferSource(ContentResolver resolver, Uri uri, TransferRequest request) {
        this.resolver = resolver; this.uri = uri; this.request = request;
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
            // File descriptor metadata is queried without reading file contents.
            try (AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r")) {
                if (afd != null) size = afd.getLength();
            } catch (Exception ignored) { /* Some cloud providers do not expose a descriptor length. */ }
        }
        if (size < 0) throw new IOException("FILE_SIZE_UNAVAILABLE: provider did not expose file size without reading content");
        String mime = resolver.getType(uri);
        TransferRequest request = new TransferRequest(UUID.randomUUID().toString(),
                com.filemind.nearby.core.TransferMetadata.sanitizeFileName(name),
                mime == null ? "application/octet-stream" : mime, size);
        return new UriTransferSource(resolver, uri, request);
    }

    public TransferRequest request() { return request; }

    public UriTransferSource withTransferId(String transferId) {
        return new UriTransferSource(resolver, uri, new TransferRequest(transferId,
                request.fileName, request.mimeType, request.sizeBytes));
    }

    public InputStream openAgain() throws IOException {
        try {
            InputStream in = resolver.openInputStream(uri);
            if (in == null) throw new IOException("SOURCE_UNAVAILABLE");
            return in;
        } catch (SecurityException e) { throw new IOException("SOURCE_PERMISSION_REVOKED", e); }
    }
}
