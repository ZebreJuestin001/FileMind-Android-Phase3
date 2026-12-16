package com.filemind.nearby.android;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import com.filemind.nearby.core.FolderDirectoryManifest;
import com.filemind.nearby.core.FolderTransferNames;
import com.filemind.nearby.core.TransferBatch;
import com.filemind.nearby.core.TransferMetadata;
import com.filemind.nearby.core.TransferRequest;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Bounded, metadata-only recursive scanner for a user-selected SAF tree.
 * It records every directory and file for a complete local preview, and separately identifies
 * directory subtrees with no files so they can be recreated after explicit receiver consent.
 * It never opens file streams or computes digests.
 */
public final class SafFolderScanner {
    public static final int MAX_FILES = TransferBatch.MAX_FILES;
    public static final int MAX_DIRECTORIES = FolderDirectoryManifest.MAX_DIRECTORIES;
    public static final int MAX_DOCUMENTS = 5000;

    private static final String[] PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    private SafFolderScanner() {}

    public static final class ScanResult {
        public final List<UriTransferSource> sources;
        /** Null when the selected folder contains no files; a directory-only transfer is valid. */
        public final TransferBatch batch;
        public final int directoriesVisited;
        public final int directoryCount;
        public final long totalBytes;
        public final FolderDirectoryManifest emptyDirectoryManifest;
        /** Complete local inventory, including non-empty and empty directories plus all files. */
        public final List<String> manifestLines;

        private ScanResult(List<UriTransferSource> sources, TransferBatch batch, int directoriesVisited,
                           int directoryCount, long totalBytes, FolderDirectoryManifest emptyDirectoryManifest,
                           List<String> manifestLines) {
            this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
            this.batch = batch;
            this.directoriesVisited = directoriesVisited;
            this.directoryCount = directoryCount;
            this.totalBytes = totalBytes;
            this.emptyDirectoryManifest = emptyDirectoryManifest;
            this.manifestLines = Collections.unmodifiableList(new ArrayList<>(manifestLines));
        }
    }

    private static final class Directory {
        final String documentId;
        final String relativePath;
        final int depth;
        Directory(String documentId, String relativePath, int depth) {
            this.documentId = documentId; this.relativePath = relativePath; this.depth = depth;
        }
    }

    private static final class Entry {
        final String documentId;
        final String name;
        final String mimeType;
        final long sizeBytes;
        final long lastModifiedMillis;
        Entry(String documentId, String name, String mimeType, long sizeBytes, long lastModifiedMillis) {
            this.documentId = documentId; this.name = name; this.mimeType = mimeType;
            this.sizeBytes = sizeBytes; this.lastModifiedMillis = Math.max(0L, lastModifiedMillis);
        }
    }

    public static ScanResult scan(Context context, Uri treeUri) throws IOException {
        if (context == null) throw new IOException("NO_CONTEXT");
        if (treeUri == null || !DocumentsContract.isTreeUri(treeUri)) {
            throw new IOException("INVALID_FOLDER_TREE_URI");
        }

        ContentResolver resolver = context.getContentResolver();
        final String rootId;
        try { rootId = DocumentsContract.getTreeDocumentId(treeUri); }
        catch (RuntimeException e) { throw new IOException("INVALID_FOLDER_TREE_URI", e); }
        if (rootId == null || rootId.trim().isEmpty()) throw new IOException("INVALID_FOLDER_TREE_ID");

        Deque<Directory> pending = new ArrayDeque<>();
        pending.addLast(new Directory(rootId, "", 0));
        Set<String> visitedDirectories = new HashSet<>();
        Set<String> seenDocuments = new HashSet<>();
        Set<String> uniqueDirectoryPaths = new HashSet<>();
        Set<String> directoriesContainingFiles = new HashSet<>();
        visitedDirectories.add(rootId);

        List<UriTransferSource> sources = new ArrayList<>();
        List<TransferRequest> requests = new ArrayList<>();
        List<String> directoryPaths = new ArrayList<>();
        List<String> manifestLines = new ArrayList<>();
        int directoriesVisited = 0;
        int documentsVisited = 0;

        while (!pending.isEmpty()) {
            Directory directory = pending.removeFirst();
            if (++directoriesVisited > MAX_DIRECTORIES + 1) {
                throw new IOException("FOLDER_TOO_MANY_DIRECTORIES");
            }

            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, directory.documentId);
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
                        if (directoryPaths.size() >= MAX_DIRECTORIES) {
                            throw new IOException("FOLDER_TOO_MANY_DIRECTORIES");
                        }
                        visitedDirectories.add(entry.documentId);
                        String safeName = TransferMetadata.sanitizeFileName(entry.name);
                        String childPath = directory.relativePath.isEmpty()
                                ? safeName : directory.relativePath + "/" + safeName;
                        String key = childPath.toLowerCase(Locale.ROOT);
                        if (!uniqueDirectoryPaths.add(key)) throw new IOException("FOLDER_PATH_COLLISION");
                        directoryPaths.add(childPath);
                        manifestLines.add("[目录] " + childPath);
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
                        entry.name, entry.mimeType, entry.sizeBytes, entry.lastModifiedMillis);
                source = source.withRelativePath(directory.relativePath);
                TransferRequest request = source.request();
                sources.add(source);
                requests.add(request);

                String displayPath = request.displayPath();
                manifestLines.add("[文件] " + displayPath + " · " + request.sizeBytes + " B");
                String ancestor = directory.relativePath;
                while (!ancestor.isEmpty()) {
                    directoriesContainingFiles.add(ancestor.toLowerCase(Locale.ROOT));
                    int slash = ancestor.lastIndexOf('/');
                    ancestor = slash < 0 ? "" : ancestor.substring(0, slash);
                }
            }
        }

        final FolderDirectoryManifest emptyManifest;
        try { emptyManifest = FolderDirectoryManifest.emptySubtrees(directoryPaths, directoriesContainingFiles); }
        catch (IllegalArgumentException e) { throw new IOException("FOLDER_DIRECTORY_MANIFEST_INVALID", e); }
        if (sources.isEmpty() && emptyManifest.isEmpty()) {
            throw new IOException("FOLDER_CONTAINS_NO_CONTENT");
        }

        final TransferBatch batch;
        try { batch = requests.isEmpty() ? null : new TransferBatch(requests); }
        catch (IllegalArgumentException e) { throw new IOException("FOLDER_MANIFEST_INVALID", e); }

        return new ScanResult(sources, batch, directoriesVisited, directoryPaths.size(),
                batch == null ? 0L : batch.totalBytes(), emptyManifest, manifestLines);
    }

    private static List<Entry> readChildren(ContentResolver resolver, Uri childrenUri) throws IOException {
        List<Entry> entries = new ArrayList<>();
        final Cursor queried;
        try {
            queried = resolver.query(childrenUri, PROJECTION, null, null, null);
        } catch (IllegalArgumentException unsupportedLastModifiedColumn) {
            // Some OEM/document providers implement the core SAF columns but reject the optional
            // last-modified column. Fall back to metadata that has always been required.
            try {
                queried = resolver.query(childrenUri, new String[]{
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE
                }, null, null, null);
            } catch (SecurityException e) {
                throw new IOException("FOLDER_PERMISSION_REVOKED", e);
            } catch (IllegalArgumentException e) {
                throw new IOException("FOLDER_PROVIDER_QUERY_FAILED", e);
            }
        } catch (SecurityException e) {
            throw new IOException("FOLDER_PERMISSION_REVOKED", e);
        }

        if (queried == null) throw new IOException("FOLDER_PROVIDER_RETURNED_NO_CURSOR");
        try (Cursor cursor = queried) {
            int idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int mimeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            int sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
            int modifiedColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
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
                long lastModified = modifiedColumn < 0 || cursor.isNull(modifiedColumn)
                        ? 0L : Math.max(0L, cursor.getLong(modifiedColumn));
                if (entries.size() >= MAX_DOCUMENTS) throw new IOException("FOLDER_TOO_MANY_DOCUMENTS");
                entries.add(new Entry(id, name, mime, size, lastModified));
            }
        } catch (SecurityException e) {
            throw new IOException("FOLDER_PERMISSION_REVOKED", e);
        }
        return entries;
    }
}
