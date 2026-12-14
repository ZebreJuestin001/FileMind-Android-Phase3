package com.filemind.nearby.android;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.Cursor;

/** Stores minimal local history; never stores Bluetooth MAC addresses or full filesystem paths. */
public final class TransferHistoryDb extends SQLiteOpenHelper {
    private static final String DB_NAME = "filemind_transfer_history.db";
    private static final int DB_VERSION = 1;

    public TransferHistoryDb(Context context) { super(context, DB_NAME, null, DB_VERSION); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE transfers (id TEXT PRIMARY KEY, direction TEXT NOT NULL, peer_label TEXT, " +
                "file_name TEXT NOT NULL, size_bytes INTEGER NOT NULL, sha256 TEXT, status TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, saved_name TEXT)");
        db.execSQL("CREATE INDEX idx_transfers_created ON transfers(created_at DESC)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Forward migrations are added here; never destructive-drop user history.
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
}
