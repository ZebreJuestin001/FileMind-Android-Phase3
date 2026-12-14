package com.filemind.nearby.android;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import com.filemind.nearby.core.IncomingTransferSession;
import com.filemind.nearby.core.CancellationToken;
import com.filemind.nearby.core.TransferMetadata;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Copies a verified private staging file into the user-selected SAF tree. */
public final class SafDirectoryWriter implements IncomingTransferSession.DestinationWriter {
    private final ContentResolver resolver;
    private final Uri treeUri;

    public SafDirectoryWriter(ContentResolver resolver, Uri treeUri) {
        if (treeUri == null) throw new IllegalArgumentException("Receive directory not selected");
        this.resolver = resolver; this.treeUri = treeUri;
    }

    @Override public void saveVerifiedFile(File stagedFile, String fileName, String mimeType,
                                           CancellationToken cancellation) throws IOException {
        String safeName = TransferMetadata.sanitizeFileName(fileName);
        String unique = uniqueName(safeName);
        String treeId = DocumentsContract.getTreeDocumentId(treeUri);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId);
        Uri created = DocumentsContract.createDocument(resolver, parent,
                mimeType == null ? "application/octet-stream" : mimeType, unique);
        if (created == null) throw new IOException("DESTINATION_CREATE_FAILED");
        boolean success = false;
        try {
            try (FileInputStream in = new FileInputStream(stagedFile);
                 OutputStream out = resolver.openOutputStream(created, "w")) {
                if (out == null) throw new IOException("DESTINATION_STREAM_UNAVAILABLE");
                byte[] buffer = new byte[64 * 1024]; int n;
                while ((n = in.read(buffer)) != -1) {
                    cancellation.throwIfCancelled();
                    if (n > 0) out.write(buffer, 0, n);
                }
                out.flush();
            }
            success = true; // Also require both streams to close successfully.
        } catch (SecurityException e) {
            throw new IOException("DESTINATION_PERMISSION_REVOKED", e);
        } finally {
            if (!success) {
                try { DocumentsContract.deleteDocument(resolver, created); } catch (Exception ignored) {}
            }
        }
    }

    private String uniqueName(String desired) throws IOException {
        String treeId = DocumentsContract.getTreeDocumentId(treeUri);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId);
        java.util.HashSet<String> names = new java.util.HashSet<>();
        String[] projection = {OpenableColumns.DISPLAY_NAME};
        try (Cursor c = resolver.query(children, projection, null, null, null)) {
            if (c != null) while (c.moveToNext()) names.add(c.getString(0));
        } catch (SecurityException e) { throw new IOException("DESTINATION_PERMISSION_REVOKED", e); }
        if (!names.contains(desired)) return desired;
        int dot = desired.lastIndexOf('.');
        String base = dot > 0 ? desired.substring(0, dot) : desired;
        String ext = dot > 0 ? desired.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            String candidate = base + " (" + i + ")" + ext;
            if (!names.contains(candidate)) return candidate;
        }
        throw new IOException("TOO_MANY_FILENAME_COLLISIONS");
    }
}
