package com.filemind.nearby.android;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import com.filemind.nearby.core.FolderTransferNames;
import com.filemind.nearby.core.TransferBatch;
import com.filemind.nearby.core.TransferRequest;
import com.filemind.nearby.core.TransferMetadata;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Bounded, metadata-only recursive scanner for a user-selected SAF tree.
 *
 * It never opens a file stream or computes a digest. Source bytes remain unopened until the
 * existing receiver-consent gate approves that individual file request.
 */
public final class SafFolderScanner {
    public static final int MAX_FILES = TransferBatch.MAX_FILES;
    public static final int MAX_DIRECTORIES = 500;
    public static final int MAX_DOCUMENTS = 5000;

    private static final String[] PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
    };

    private SafFolderScanner() {}

    public static final class ScanResult {
        public final List<UriTransferSource> sources;
        public final TransferBatch batch;
        public final int directoriesVisited;

        private ScanResult(List<UriTransferSource> sources, TransferBatch batch, int directoriesVisited) {
            this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
            this.batch = batch;
            this.directoriesVisited = directoriesVisited;
        }
    }

    private static final class Directory {
        final String documentId;
        final String relativePath;
        final int depth;

        Directory(String documentId, String relativePath, int depth) {
            this.documentId = documentId;
            this.relativePath = relativePath;
            this.depth = depth;
        }
    }

    private static final class Entry {
        final String documentId;
        final String name;
        final String mimeType;
        final long sizeBytes;

        Entry(String documentId, String name, String mimeType, long sizeBytes) {
            this.documentId = documentId;
            this.name = name;
            this.mimeType = mimeType;
            this.sizeBytes = sizeBytes;
        }
    }

    public static ScanResult scan(Context context, Uri treeUri) throws IOException {
        if (context == null) throw new IOException("NO_CONTEXT");
        if (treeUri == null || !DocumentsContract.isTreeUri(treeUri)) {
            throw new IOException("INVALID_FOLDER_TREE_URI");
        }

        ContentResolver resolver = context.getContentResolver();
        final String rootId;
        try {
            rootId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (RuntimeException e) {
            throw new IOException("INVALID_FOLDER_TREE_URI", e);
        }
        if (rootId == null || rootId.trim().isEmpty()) throw new IOException("INVALID_FOLDER_TREE_ID");

        // Paths are relative to the selected tree root, not the root folder's display name.
        Deque<Directory> pending = new ArrayDeque<>();
        pending.addLast(new Directory(rootId, "", 0));
        Set<String> visitedDirectories = new HashSet<>();
        Set<String> seenDocuments = new HashSet<>();
        visitedDirectories.add(rootId);

        List<UriTransferSource> sources = new ArrayList<>();
        List<TransferRequest> requests = new ArrayList<>();
        int directoriesVisited = 0;
        int documentsVisited = 0;

        while (!pending.isEmpty()) {
            Directory directory = pending.removeFirst();
            if (++directoriesVisited > MAX_DIRECTORIES) {
                throw new IOException("FOLDER_TOO_MANY_DIRECTORIES");
            }

            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                    treeUri, directory.documentId);
            List<Entry> entries = readChildren(resolver, childrenUri);
            entries.sort(Comparator.comparing((Entry e) -> e.name,
                    String.CASE_INSENSITIVE_ORDER).thenComparing(e -> e.documentId));

            for (Entry entry : entries) {
                if (++documentsVisited > MAX_DOCUMENTS) throw new IOException("FOLDER_TOO_MANY_DOCUMENTS");
                if (!seenDocuments.add(entry.documentId)) continue;

                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(entry.mimeType)) {
                    int childDepth = directory.depth + 1;
                    if (childDepth > FolderTransferNames.MAX_DEPTH) {
                        throw new IOException("FOLDER_MAX_DEPTH_EXCEEDED");
                    }
                    if (!visitedDirectories.contains(entry.documentId)) {
                        if (visitedDirectories.size() >= MAX_DIRECTORIES) {
                            throw new IOException("FOLDER_TOO_MANY_DIRECTORIES");
                        }
                        visitedDirectories.add(entry.documentId);
                        String safeDirectoryName = TransferMetadata.sanitizeFileName(entry.name);
                        String childPath = directory.relativePath.isEmpty()
                                ? safeDirectoryName : directory.relativePath + "/" + safeDirectoryName;
                        pending.addLast(new Directory(entry.documentId, childPath, childDepth));
                    }
                    continue;
                }

                if (sources.size() >= MAX_FILES) throw new IOException("FOLDER_TOO_MANY_FILES");
                if (entry.sizeBytes < 0) {
                    throw new IOException("FOLDER_FILE_SIZE_UNAVAILABLE: provider omitted size metadata");
                }
                Uri documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.documentId);
                UriTransferSource source = UriTransferSource.prepare(context, documentUri,
                        entry.name, entry.mimeType, entry.sizeBytes);
                // Preserve the original leaf name and carry only its relative directory path.
                source = source.withRelativePath(directory.relativePath);
                sources.add(source);
                requests.add(source.request());
            }
        }

        if (sources.isEmpty()) throw new IOException("FOLDER_CONTAINS_NO_FILES");
        final TransferBatch batch;
        try {
            batch = new TransferBatch(requests);
        } catch (IllegalArgumentException e) {
            throw new IOException("FOLDER_MANIFEST_INVALID", e);
        }
        return new ScanResult(sources, batch, directoriesVisited);
    }

    private static List<Entry> readChildren(ContentResolver resolver, Uri childrenUri) throws IOException {
        List<Entry> entries = new ArrayList<>();
        try (Cursor cursor = resolver.query(childrenUri, PROJECTION, null, null, null)) {
            if (cursor == null) throw new IOException("FOLDER_PROVIDER_RETURNED_NO_CURSOR");
            int idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int mimeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            int sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
            if (idColumn < 0) throw new IOException("FOLDER_PROVIDER_MISSING_DOCUMENT_ID");

            while (cursor.moveToNext()) {
                String id = cursor.getString(idColumn);
                if (id == null || id.trim().isEmpty()) throw new IOException("FOLDER_ENTRY_ID_MISSING");
                String name = nameColumn < 0 || cursor.isNull(nameColumn)
                        ? "unnamed" : cursor.getString(nameColumn);
                String mime = mimeColumn < 0 || cursor.isNull(mimeColumn)
                        ? null : cursor.getString(mimeColumn);
                long size = sizeColumn < 0 || cursor.isNull(sizeColumn)
                        ? -1L : cursor.getLong(sizeColumn);
                if (entries.size() >= MAX_DOCUMENTS) throw new IOException("FOLDER_TOO_MANY_DOCUMENTS");
                entries.add(new Entry(id, name, mime, size));
            }
        } catch (SecurityException e) {
            throw new IOException("FOLDER_PERMISSION_REVOKED", e);
        } catch (IllegalArgumentException e) {
            throw new IOException("FOLDER_PROVIDER_QUERY_FAILED", e);
        }
        return entries;
    }

    private static String readDocumentName(ContentResolver resolver, Uri documentUri) throws IOException {
        String[] projection = {DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor cursor = resolver.query(documentUri, projection, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            int column = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            return column < 0 || cursor.isNull(column) ? null : cursor.getString(column);
        } catch (SecurityException e) {
            throw new IOException("FOLDER_PERMISSION_REVOKED", e);
        }
    }
}
