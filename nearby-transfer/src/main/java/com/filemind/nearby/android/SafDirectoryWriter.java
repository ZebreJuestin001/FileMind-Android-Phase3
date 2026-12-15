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
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import com.filemind.nearby.core.TransferDigest;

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
        String expectedHash = TransferDigest.sha256(stagedFile, cancellation);
        checkWorkerInterrupted();
        long expectedLength = stagedFile.length();
        String treeId = DocumentsContract.getTreeDocumentId(treeUri);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId);
        Uri created;
        try {
            created = DocumentsContract.createDocument(resolver, parent,
                    mimeType == null ? "application/octet-stream" : mimeType, unique);
        } catch (SecurityException e) {
            throw new IOException("DESTINATION_PERMISSION_REVOKED", e);
        }
        if (created == null) throw new IOException("DESTINATION_CREATE_FAILED");
        boolean success = false;
        try {
            long copied = 0;
            try (FileInputStream in = new FileInputStream(stagedFile);
                 OutputStream out = resolver.openOutputStream(created, "w")) {
                if (out == null) throw new IOException("DESTINATION_STREAM_UNAVAILABLE");
                byte[] buffer = new byte[64 * 1024]; int n;
                while ((n = in.read(buffer)) != -1) {
                    checkWorkerInterrupted();
                    cancellation.throwIfCancelled();
                    if (n > 0) { out.write(buffer, 0, n); copied += n; }
                }
                checkWorkerInterrupted();
                out.flush();
            }
            if (copied != expectedLength) throw new IOException("DESTINATION_LENGTH_MISMATCH");
            // Verify what the SAF provider actually stored, not merely what was passed to write().
            checkWorkerInterrupted();
            cancellation.throwIfCancelled();
            try (InputStream verify = resolver.openInputStream(created)) {
                if (verify == null || !expectedHash.equals(TransferDigest.sha256(verify, cancellation))) {
                    throw new IOException("DESTINATION_READBACK_SHA256_MISMATCH");
                }
            }
            checkWorkerInterrupted();
            cancellation.throwIfCancelled();
            success = true;
        } catch (SecurityException e) {
            throw new IOException("DESTINATION_PERMISSION_REVOKED", e);
        } finally {
            if (!success) {
                try { DocumentsContract.deleteDocument(resolver, created); } catch (Exception ignored) {}
            }
        }
    }

    private static void checkWorkerInterrupted() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("TRANSFER_INTERRUPTED");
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
