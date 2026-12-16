package com.filemind.nearby.android;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import com.filemind.nearby.core.IncomingTransferSession;
import com.filemind.nearby.core.CancellationToken;
import com.filemind.nearby.core.TransferMetadata;
import com.filemind.nearby.core.TransferDigest;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Copies verified staging files into the user-selected SAF tree, recreating safe relative folders. */
public final class SafDirectoryWriter implements IncomingTransferSession.DestinationWriter {
    private static final String[] CHILD_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
    };

    private final ContentResolver resolver;
    private final Uri treeUri;

    public SafDirectoryWriter(ContentResolver resolver, Uri treeUri) {
        if (treeUri == null) throw new IllegalArgumentException("Receive directory not selected");
        this.resolver = resolver; this.treeUri = treeUri;
    }

    @Override public void saveVerifiedFile(File stagedFile, String fileName, String mimeType,
                                           CancellationToken cancellation) throws IOException {
        saveVerifiedFile(stagedFile, fileName, mimeType, cancellation, "");
    }

    @Override public void saveVerifiedFile(File stagedFile, String fileName, String mimeType,
                                           CancellationToken cancellation, String relativePath) throws IOException {
        final String safePath;
        try {
            safePath = TransferMetadata.sanitizeRelativePath(relativePath);
        } catch (IllegalArgumentException e) {
            throw new IOException("DESTINATION_RELATIVE_PATH_INVALID", e);
        }
        String safeName = TransferMetadata.sanitizeFileName(fileName);
        String expectedHash = TransferDigest.sha256(stagedFile, cancellation);
        checkWorkerInterrupted();
        long expectedLength = stagedFile.length();

        // Resolve/create each directory only inside the tree URI explicitly selected by the user.
        Uri parent = ensureParentDirectory(safePath);
        String unique = uniqueName(parent, safeName);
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

    @Override public int createDirectories(com.filemind.nearby.core.FolderDirectoryManifest manifest,
                                            CancellationToken cancellation) throws IOException {
        if (manifest == null) throw new IOException("DIRECTORY_MANIFEST_NULL");
        int completed = 0;
        for (String relativePath : manifest.paths()) {
            checkWorkerInterrupted();
            cancellation.throwIfCancelled();
            // Idempotent: existing unambiguous directories are reused, so a retry is safe.
            ensureParentDirectory(relativePath);
            completed++;
        }
        return completed;
    }

    private Uri ensureParentDirectory(String relativePath) throws IOException {
        final String rootId;
        try {
            rootId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (RuntimeException e) {
            throw new IOException("DESTINATION_TREE_URI_INVALID", e);
        }
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId);
        if (relativePath.isEmpty()) return parent;

        for (String segment : relativePath.split("/")) {
            String parentId;
            try {
                parentId = DocumentsContract.getDocumentId(parent);
            } catch (RuntimeException e) {
                throw new IOException("DESTINATION_PARENT_URI_INVALID", e);
            }
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
            Uri matchingDirectory = null;
            boolean conflictingFile = false;
            int matchingCount = 0;
            try (Cursor cursor = resolver.query(children, CHILD_PROJECTION, null, null, null)) {
                if (cursor == null) throw new IOException("DESTINATION_CHILD_QUERY_FAILED");
                int idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int mimeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                if (idColumn < 0 || nameColumn < 0 || mimeColumn < 0) {
                    throw new IOException("DESTINATION_PROVIDER_MISSING_COLUMNS");
                }
                while (cursor.moveToNext()) {
                    String name = cursor.getString(nameColumn);
                    if (name == null || !name.equalsIgnoreCase(segment)) continue;
                    matchingCount++;
                    String mime = cursor.getString(mimeColumn);
                    if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        conflictingFile = true;
                    } else {
                        String childId = cursor.getString(idColumn);
                        if (childId == null || childId.trim().isEmpty()) {
                            throw new IOException("DESTINATION_CHILD_ID_MISSING");
                        }
                        matchingDirectory = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
                    }
                }
            } catch (SecurityException e) {
                throw new IOException("DESTINATION_PERMISSION_REVOKED", e);
            }
            if (conflictingFile || matchingCount > 1) {
                throw new IOException("DESTINATION_PATH_CONFLICT");
            }
            if (matchingDirectory != null) {
                parent = matchingDirectory;
                continue;
            }
            try {
                Uri createdDirectory = DocumentsContract.createDocument(resolver, parent,
                        DocumentsContract.Document.MIME_TYPE_DIR, segment);
                if (createdDirectory == null) throw new IOException("DESTINATION_DIRECTORY_CREATE_FAILED");
                String childId = DocumentsContract.getDocumentId(createdDirectory);
                if (childId == null || childId.trim().isEmpty()) {
                    throw new IOException("DESTINATION_DIRECTORY_ID_MISSING");
                }
                parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
            } catch (SecurityException e) {
                throw new IOException("DESTINATION_PERMISSION_REVOKED", e);
            } catch (IllegalArgumentException e) {
                throw new IOException("DESTINATION_DIRECTORY_CREATE_FAILED", e);
            }
        }
        return parent;
    }

    private String uniqueName(Uri parent, String desired) throws IOException {
        final String parentId;
        try {
            parentId = DocumentsContract.getDocumentId(parent);
        } catch (RuntimeException e) {
            throw new IOException("DESTINATION_PARENT_URI_INVALID", e);
        }
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        Set<String> names = new HashSet<>();
        String[] projection = {OpenableColumns.DISPLAY_NAME};
        try (Cursor cursor = resolver.query(children, projection, null, null, null)) {
            if (cursor == null) throw new IOException("DESTINATION_CHILD_QUERY_FAILED");
            while (cursor.moveToNext()) {
                String name = cursor.getString(0);
                if (name != null) names.add(name.toLowerCase(Locale.ROOT));
            }
        } catch (SecurityException e) {
            throw new IOException("DESTINATION_PERMISSION_REVOKED", e);
        }
        if (!names.contains(desired.toLowerCase(Locale.ROOT))) return desired;
        int dot = desired.lastIndexOf('.');
        String base = dot > 0 ? desired.substring(0, dot) : desired;
        String extension = dot > 0 ? desired.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            String marker = " (" + i + ")";
            int maxExtension = Math.max(0, 180 - marker.length() - 1);
            String safeExtension = extension.length() > maxExtension
                    ? extension.substring(extension.length() - maxExtension) : extension;
            int maxBase = Math.max(1, 180 - marker.length() - safeExtension.length());
            String safeBase = base.length() > maxBase ? base.substring(0, maxBase) : base;
            String candidate = safeBase + marker + safeExtension;
            if (!names.contains(candidate.toLowerCase(Locale.ROOT))) return candidate;
        }
        throw new IOException("TOO_MANY_FILENAME_COLLISIONS");
    }

    private static void checkWorkerInterrupted() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("TRANSFER_INTERRUPTED");
        }
    }
}
