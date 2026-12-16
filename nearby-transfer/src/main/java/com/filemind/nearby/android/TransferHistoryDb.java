package com.filemind.nearby.android;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.filemind.nearby.core.FolderDirectoryManifest;
import com.filemind.nearby.core.TransferRequest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Stores transfer history and durable folder-job state.
 * Only the user-selected SAF tree URI and paths relative to that tree are retained; no Bluetooth
 * MAC address or absolute filesystem path is stored.
 */
public final class TransferHistoryDb extends SQLiteOpenHelper {
    private static final String DB_NAME = "filemind_transfer_history.db";
    private static final int DB_VERSION = 2;

    public TransferHistoryDb(Context context) { super(context, DB_NAME, null, DB_VERSION); }

    @Override public void onCreate(SQLiteDatabase db) {
        createHistoryTable(db);
        createFolderTaskTables(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) createFolderTaskTables(db);
    }

    private static void createHistoryTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS transfers (id TEXT PRIMARY KEY, direction TEXT NOT NULL, peer_label TEXT, " +
                "file_name TEXT NOT NULL, size_bytes INTEGER NOT NULL, sha256 TEXT, status TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, saved_name TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_transfers_created ON transfers(created_at DESC)");
    }

    private static void createFolderTaskTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS folder_tasks (" +
                "task_id TEXT PRIMARY KEY, peer_label TEXT NOT NULL, source_tree_uri TEXT NOT NULL, " +
                "status TEXT NOT NULL, total_files INTEGER NOT NULL, total_bytes INTEGER NOT NULL, " +
                "total_directories INTEGER NOT NULL, empty_directory_count INTEGER NOT NULL, " +
                "directories_completed INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_folder_tasks_updated ON folder_tasks(updated_at DESC)");
        db.execSQL("CREATE TABLE IF NOT EXISTS folder_task_items (" +
                "task_id TEXT NOT NULL, ordinal INTEGER NOT NULL, transfer_id TEXT NOT NULL, " +
                "relative_path TEXT NOT NULL, file_name TEXT NOT NULL, mime_type TEXT NOT NULL, " +
                "size_bytes INTEGER NOT NULL, last_modified INTEGER NOT NULL DEFAULT 0, " +
                "status TEXT NOT NULL, bytes_transferred INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(task_id, transfer_id), UNIQUE(task_id, ordinal))");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_folder_items_task_order ON folder_task_items(task_id, ordinal)");
        db.execSQL("CREATE TABLE IF NOT EXISTS folder_task_directories (" +
                "task_id TEXT NOT NULL, ordinal INTEGER NOT NULL, relative_path TEXT NOT NULL, " +
                "status TEXT NOT NULL, PRIMARY KEY(task_id, ordinal), UNIQUE(task_id, relative_path))");
    }

    public static final class FolderTaskSummary {
        public final String taskId;
        public final String peerLabel;
        public final String sourceTreeUri;
        public final String status;
        public final int totalFiles;
        public final long totalBytes;
        public final int totalDirectories;
        public final int emptyDirectoryCount;
        public final boolean directoriesCompleted;
        public final long updatedAt;

        private FolderTaskSummary(Cursor c) {
            taskId = c.getString(0); peerLabel = c.getString(1); sourceTreeUri = c.getString(2);
            status = c.getString(3); totalFiles = c.getInt(4); totalBytes = c.getLong(5);
            totalDirectories = c.getInt(6); emptyDirectoryCount = c.getInt(7);
            directoriesCompleted = c.getInt(8) != 0; updatedAt = c.getLong(9);
        }
    }

    public static final class FolderTaskItem {
        public final int ordinal;
        public final String transferId;
        public final String relativePath;
        public final String fileName;
        public final String mimeType;
        public final long sizeBytes;
        public final long lastModifiedMillis;
        public final String status;
        public final long bytesTransferred;

        private FolderTaskItem(Cursor c) {
            ordinal = c.getInt(0); transferId = c.getString(1); relativePath = c.getString(2);
            fileName = c.getString(3); mimeType = c.getString(4); sizeBytes = c.getLong(5);
            lastModifiedMillis = c.getLong(6); status = c.getString(7); bytesTransferred = c.getLong(8);
        }

        public String displayPath() {
            return relativePath == null || relativePath.isEmpty() ? fileName : relativePath + "/" + fileName;
        }
    }

    public Cursor findInterrupted(String fileName, long size, String sha256) {
        return getReadableDatabase().rawQuery(
                "SELECT id,direction,peer_label,file_name,size_bytes,sha256,status,created_at,saved_name " +
                "FROM transfers WHERE direction='OUT' AND status='INTERRUPTED' AND file_name=? " +
                "AND size_bytes=? AND sha256=? ORDER BY created_at DESC LIMIT 1",
                new String[]{fileName, Long.toString(size), sha256});
    }

    /** Finds a prior interrupted outgoing transfer for the same visible peer and file metadata. */
    public String findInterruptedTransferId(String fileName, long size, String peerLabel) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id FROM transfers WHERE direction='OUT' AND status='INTERRUPTED' " +
                "AND file_name=? AND size_bytes=? AND COALESCE(peer_label,'')=? " +
                "ORDER BY created_at DESC LIMIT 1",
                new String[]{fileName, Long.toString(size), peerLabel == null ? "" : peerLabel})) {
            return c != null && c.moveToFirst() ? c.getString(0) : null;
        }
    }

    public int updateStatus(String id, String status) {
        ContentValues v = new ContentValues(); v.put("status", status);
        return getWritableDatabase().update("transfers", v, "id=?", new String[]{id});
    }

    public Cursor recent(int limit) {
        int safeLimit = Math.max(1, Math.min(500, limit));
        return getReadableDatabase().rawQuery(
                "SELECT id,direction,peer_label,file_name,size_bytes,sha256,status,created_at,saved_name " +
                "FROM transfers ORDER BY created_at DESC LIMIT ?", new String[]{Integer.toString(safeLimit)});
    }

    public long add(String id, String direction, String peerLabel, String fileName, long size,
                    String sha256, String status, String savedName) {
        ContentValues v = new ContentValues();
        v.put("id", id); v.put("direction", direction); v.put("peer_label", peerLabel);
        v.put("file_name", fileName); v.put("size_bytes", size); v.put("sha256", sha256);
        v.put("status", status); v.put("created_at", System.currentTimeMillis()); v.put("saved_name", savedName);
        return getWritableDatabase().insertWithOnConflict("transfers", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** Creates the durable task and all file items atomically before any Bluetooth connection. */
    public void createFolderTask(String taskId, String peerLabel, String sourceTreeUri,
                                 List<UriTransferSource> sources, FolderDirectoryManifest emptyDirectories,
                                 int totalDirectories) {
        if (taskId == null || peerLabel == null || sourceTreeUri == null || sources == null) {
            throw new IllegalArgumentException("FOLDER_TASK_ARGUMENT_MISSING");
        }
        long totalBytes = 0L;
        for (UriTransferSource source : sources) {
            TransferRequest request = source.request();
            if (Long.MAX_VALUE - totalBytes < request.sizeBytes) throw new IllegalArgumentException("FOLDER_TASK_SIZE_OVERFLOW");
            totalBytes += request.sizeBytes;
        }
        FolderDirectoryManifest dirs = emptyDirectories == null ? FolderDirectoryManifest.empty() : emptyDirectories;
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        db.beginTransaction();
        try {
            ContentValues task = new ContentValues();
            task.put("task_id", taskId); task.put("peer_label", peerLabel);
            task.put("source_tree_uri", sourceTreeUri); task.put("status", "READY");
            task.put("total_files", sources.size()); task.put("total_bytes", totalBytes);
            task.put("total_directories", Math.max(0, totalDirectories));
            task.put("empty_directory_count", dirs.size());
            task.put("directories_completed", dirs.isEmpty() ? 1 : 0);
            task.put("created_at", now); task.put("updated_at", now);
            db.insertOrThrow("folder_tasks", null, task);

            for (int i = 0; i < sources.size(); i++) {
                UriTransferSource source = sources.get(i);
                TransferRequest request = source.request();
                ContentValues item = new ContentValues();
                item.put("task_id", taskId); item.put("ordinal", i); item.put("transfer_id", request.transferId);
                item.put("relative_path", request.relativePath); item.put("file_name", request.fileName);
                item.put("mime_type", request.mimeType); item.put("size_bytes", request.sizeBytes);
                item.put("last_modified", source.lastModifiedMillis()); item.put("status", "PENDING");
                item.put("bytes_transferred", 0L);
                db.insertOrThrow("folder_task_items", null, item);
            }
            for (int i = 0; i < dirs.size(); i++) {
                ContentValues directory = new ContentValues();
                directory.put("task_id", taskId); directory.put("ordinal", i);
                directory.put("relative_path", dirs.paths().get(i)); directory.put("status", "PENDING");
                db.insertOrThrow("folder_task_directories", null, directory);
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    public FolderTaskSummary getFolderTask(String taskId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT task_id,peer_label,source_tree_uri,status,total_files,total_bytes,total_directories," +
                        "empty_directory_count,directories_completed,updated_at FROM folder_tasks WHERE task_id=?",
                new String[]{taskId})) {
            return c != null && c.moveToFirst() ? new FolderTaskSummary(c) : null;
        }
    }

    public List<FolderTaskSummary> resumableFolderTasks() {
        List<FolderTaskSummary> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT task_id,peer_label,source_tree_uri,status,total_files,total_bytes,total_directories," +
                        "empty_directory_count,directories_completed,updated_at FROM folder_tasks " +
                        "WHERE status IN ('READY','PAUSED','PARTIAL','CANCELLED') ORDER BY updated_at DESC LIMIT 20", null)) {
            while (c != null && c.moveToNext()) result.add(new FolderTaskSummary(c));
        }
        return Collections.unmodifiableList(result);
    }

    public List<FolderTaskItem> folderTaskItems(String taskId) {
        List<FolderTaskItem> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT ordinal,transfer_id,relative_path,file_name,mime_type,size_bytes,last_modified,status,bytes_transferred " +
                        "FROM folder_task_items WHERE task_id=? ORDER BY ordinal ASC", new String[]{taskId})) {
            while (c != null && c.moveToNext()) result.add(new FolderTaskItem(c));
        }
        return Collections.unmodifiableList(result);
    }

    public List<String> folderTaskDirectoryPaths(String taskId) {
        List<String> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT relative_path FROM folder_task_directories WHERE task_id=? ORDER BY ordinal ASC",
                new String[]{taskId})) {
            while (c != null && c.moveToNext()) result.add(c.getString(0));
        }
        return Collections.unmodifiableList(result);
    }

    public void recoverRunningFolderTasks() {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        db.beginTransaction();
        try {
            ContentValues item = new ContentValues(); item.put("status", "INTERRUPTED");
            db.update("folder_task_items", item, "status='RUNNING'", null);
            ContentValues task = new ContentValues(); task.put("status", "PAUSED"); task.put("updated_at", now);
            db.update("folder_tasks", task, "status='RUNNING'", null);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    public void updateFolderTaskStatus(String taskId, String status) {
        ContentValues v = new ContentValues(); v.put("status", status); v.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("folder_tasks", v, "task_id=?", new String[]{taskId});
    }

    public void updateFolderTaskSourceUri(String taskId, String sourceTreeUri) {
        ContentValues v = new ContentValues(); v.put("source_tree_uri", sourceTreeUri);
        v.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("folder_tasks", v, "task_id=?", new String[]{taskId});
    }

    public void updateFolderDirectoriesCompleted(String taskId) {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        db.beginTransaction();
        try {
            ContentValues directory = new ContentValues(); directory.put("status", "COMPLETED");
            db.update("folder_task_directories", directory, "task_id=?", new String[]{taskId});
            ContentValues task = new ContentValues(); task.put("directories_completed", 1);
            task.put("updated_at", now);
            db.update("folder_tasks", task, "task_id=?", new String[]{taskId});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    public void updateFolderItemStatus(String taskId, String transferId, String status) {
        ContentValues v = new ContentValues(); v.put("status", status);
        if ("RUNNING".equals(status) || "PENDING".equals(status)) v.put("bytes_transferred", 0L);
        getWritableDatabase().update("folder_task_items", v,
                "task_id=? AND transfer_id=?", new String[]{taskId, transferId});
        touchFolderTask(taskId);
    }

    public void updateFolderItemProgress(String taskId, String transferId, long transferred) {
        ContentValues v = new ContentValues(); v.put("bytes_transferred", Math.max(0L, transferred));
        getWritableDatabase().update("folder_task_items", v,
                "task_id=? AND transfer_id=?", new String[]{taskId, transferId});
    }

    public boolean areFolderTaskItemsComplete(String taskId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM folder_task_items WHERE task_id=? AND status NOT IN ('COMPLETED','SKIPPED')",
                new String[]{taskId})) {
            return c != null && c.moveToFirst() && c.getInt(0) == 0;
        }
    }

    public boolean areFolderDirectoriesComplete(String taskId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT directories_completed FROM folder_tasks WHERE task_id=?", new String[]{taskId})) {
            return c != null && c.moveToFirst() && c.getInt(0) != 0;
        }
    }

    private void touchFolderTask(String taskId) {
        ContentValues v = new ContentValues(); v.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("folder_tasks", v, "task_id=?", new String[]{taskId});
    }
}
