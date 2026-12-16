package com.filemind.nearby.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.zip.CRC32;

/** Versioned binary framing for RFCOMM. Pre-consent frames contain metadata only, never hashes or file bytes. */
public final class TransferProtocol {
    private TransferProtocol() {}

    public static final int MAGIC = 0x464D5431; // FMT1
    public static final int VERSION = 1;
    public static final int CHUNK_BYTES = 32 * 1024;
    private static final int TYPE_REQUEST = 1;
    private static final int TYPE_APPROVAL = 2;
    private static final int TYPE_CHUNK = 3;
    private static final int TYPE_ACK = 4;
    private static final int TYPE_COMPLETE = 5;
    private static final int TYPE_RESULT = 6;
    private static final int TYPE_CANCEL = 7;
    private static final int TYPE_HASH = 8;
    private static final int TYPE_RESUME_DECISION = 9;
    private static final int TYPE_FOLDER_DIRECTORY_MANIFEST = 10;
    private static final int TYPE_FOLDER_DIRECTORY_MANIFEST_RESULT = 11;

    public static final class Decision {
        public final boolean accepted;
        public final long resumeOffset;
        public final String reason;
        public Decision(boolean accepted, long resumeOffset, String reason) {
            this.accepted = accepted; this.resumeOffset = resumeOffset;
            this.reason = reason == null ? "" : reason;
        }
    }

    public static final class IncomingFrame {
        public final TransferRequest request;
        public final FolderDirectoryManifest directoryManifest;
        private IncomingFrame(TransferRequest request, FolderDirectoryManifest directoryManifest) {
            this.request = request; this.directoryManifest = directoryManifest;
        }
        public boolean isDirectoryManifest() { return directoryManifest != null; }
    }

    public static final class Chunk {
        public final long offset;
        public final byte[] bytes;
        public Chunk(long offset, byte[] bytes) { this.offset = offset; this.bytes = bytes; }
    }

    public static final class Result {
        public final boolean success;
        public final String message;
        public Result(boolean success, String message) {
            this.success = success; this.message = message == null ? "" : message;
        }
    }

    public static final int FOLDER_PATH_VERSION = 2;

    public static void writeRequest(DataOutputStream out, TransferMetadata m) throws IOException {
        writeRequest(out, new TransferRequest(m.transferId, m.fileName, m.mimeType,
                m.sizeBytes, m.relativePath));
    }

    /**
     * V1 remains byte-for-byte unchanged for ordinary files. Folder entries use V2 to carry
     * a bounded relative directory path; V1.8 receivers accept both versions.
     */
    public static void writeRequest(DataOutputStream out, TransferRequest request) throws IOException {
        int version = request.relativePath.isEmpty() ? VERSION : FOLDER_PATH_VERSION;
        synchronized (out) {
            out.writeInt(MAGIC); out.writeShort(version); out.writeByte(TYPE_REQUEST);
            out.writeUTF(request.transferId); out.writeUTF(request.fileName); out.writeUTF(request.mimeType);
            out.writeLong(request.sizeBytes);
            if (version == FOLDER_PATH_VERSION) out.writeUTF(request.relativePath);
            out.flush();
        }
    }

    public static final int FOLDER_MANIFEST_VERSION = 3;

    /** Sends only directory paths for empty directory trees; no file names, sizes or bytes. */
    public static void writeFolderDirectoryManifest(DataOutputStream out,
                                                    FolderDirectoryManifest manifest) throws IOException {
        if (manifest == null || manifest.isEmpty()) throw new IOException("DIRECTORY_MANIFEST_EMPTY");
        synchronized (out) {
            out.writeInt(MAGIC);
            out.writeShort(FOLDER_MANIFEST_VERSION);
            out.writeByte(TYPE_FOLDER_DIRECTORY_MANIFEST);
            out.writeShort(manifest.size());
            for (String path : manifest.paths()) out.writeUTF(path);
            out.flush();
        }
    }

    public static void writeFolderDirectoryManifestResult(DataOutputStream out,
                                                          boolean accepted, int completedDirectories,
                                                          String reason) throws IOException {
        if (completedDirectories < 0 || completedDirectories > FolderDirectoryManifest.MAX_DIRECTORIES
                || (!accepted && completedDirectories != 0)) {
            throw new IOException("INVALID_DIRECTORY_MANIFEST_RESULT");
        }
        synchronized (out) {
            out.writeByte(TYPE_FOLDER_DIRECTORY_MANIFEST_RESULT);
            out.writeBoolean(accepted);
            out.writeInt(completedDirectories);
            out.writeUTF(bounded(reason, 160));
            out.flush();
        }
    }

    public static void writeFolderDirectoryManifestResult(DataOutputStream out,
                                                          boolean accepted, String reason) throws IOException {
        writeFolderDirectoryManifestResult(out, accepted, 0, reason);
    }

    public static Decision readFolderDirectoryManifestResult(DataInputStream in) throws IOException {
        expectType(in, TYPE_FOLDER_DIRECTORY_MANIFEST_RESULT);
        boolean accepted = in.readBoolean();
        int completedDirectories = in.readInt();
        String reason = in.readUTF();
        if (completedDirectories < 0 || completedDirectories > FolderDirectoryManifest.MAX_DIRECTORIES
                || (!accepted && completedDirectories != 0)) {
            throw new IOException("INVALID_DIRECTORY_MANIFEST_RESULT");
        }
        return new Decision(accepted, completedDirectories, reason);
    }

    /** Reads the next request/control frame on a batch connection. */
    public static IncomingFrame readIncomingFrame(DataInputStream in) throws IOException {
        int magic = in.readInt();
        int version = in.readUnsignedShort();
        int type = in.readUnsignedByte();
        if (magic != MAGIC) throw new IOException("BAD_MAGIC");
        if (type == TYPE_REQUEST) {
            if (version != VERSION && version != FOLDER_PATH_VERSION) throw new IOException("UNSUPPORTED_VERSION");
            try {
                String id = in.readUTF();
                String name = in.readUTF();
                String mime = in.readUTF();
                long size = in.readLong();
                String relativePath = version == FOLDER_PATH_VERSION ? in.readUTF() : "";
                return new IncomingFrame(new TransferRequest(id, name, mime, size, relativePath), null);
            } catch (IllegalArgumentException e) { throw new IOException("INVALID_REQUEST", e); }
        }
        if (type == TYPE_FOLDER_DIRECTORY_MANIFEST) {
            if (version != FOLDER_MANIFEST_VERSION) throw new IOException("UNSUPPORTED_FOLDER_MANIFEST_VERSION");
            int count = in.readUnsignedShort();
            if (count < 1 || count > FolderDirectoryManifest.MAX_DIRECTORIES) {
                throw new IOException("INVALID_DIRECTORY_MANIFEST_COUNT");
            }
            try {
                java.util.List<String> paths = new java.util.ArrayList<>(count);
                for (int i = 0; i < count; i++) paths.add(in.readUTF());
                return new IncomingFrame(null, new FolderDirectoryManifest(paths));
            } catch (IllegalArgumentException e) { throw new IOException("INVALID_DIRECTORY_MANIFEST", e); }
        }
        throw new IOException("UNEXPECTED_INCOMING_FRAME_" + type);
    }

    public static TransferRequest readRequest(DataInputStream in) throws IOException {
        IncomingFrame frame = readIncomingFrame(in);
        if (frame.request == null) throw new IOException("EXPECTED_REQUEST");
        return frame.request;
    }

    /** Receiver's explicit UI decision. A false result ends the session before hash or file bytes are sent. */
    public static void writeApproval(DataOutputStream out, boolean accepted, String reason) throws IOException {
        synchronized (out) { out.writeByte(TYPE_APPROVAL); out.writeBoolean(accepted); out.writeUTF(bounded(reason, 160)); out.flush(); }
    }

    public static Decision readApproval(DataInputStream in) throws IOException {
        expectType(in, TYPE_APPROVAL);
        return new Decision(in.readBoolean(), 0, in.readUTF());
    }

    /** Sent only after receiver approval, so a rejected request does not reveal a content fingerprint. */
    public static void writeHash(DataOutputStream out, String sha256) throws IOException {
        if (sha256 == null || !sha256.matches("[0-9a-fA-F]{64}")) throw new IOException("INVALID_HASH");
        synchronized (out) { out.writeByte(TYPE_HASH); out.writeUTF(sha256.toLowerCase(java.util.Locale.ROOT)); out.flush(); }
    }

    public static String readHash(DataInputStream in) throws IOException {
        expectType(in, TYPE_HASH); String hash = in.readUTF();
        if (!hash.matches("[0-9a-fA-F]{64}")) throw new IOException("INVALID_HASH");
        return hash.toLowerCase(java.util.Locale.ROOT);
    }

    public static void writeResumeDecision(DataOutputStream out, boolean accepted, long resumeOffset, String reason) throws IOException {
        synchronized (out) {
            out.writeByte(TYPE_RESUME_DECISION); out.writeBoolean(accepted); out.writeLong(resumeOffset);
            out.writeUTF(bounded(reason, 160)); out.flush();
        }
    }

    public static Decision readResumeDecision(DataInputStream in, long totalBytes) throws IOException {
        expectType(in, TYPE_RESUME_DECISION);
        boolean accepted = in.readBoolean(); long offset = in.readLong(); String reason = in.readUTF();
        if (offset < 0 || offset > totalBytes) throw new IOException("INVALID_RESUME_OFFSET");
        if (!accepted && offset != 0) throw new IOException("INVALID_REJECT_OFFSET");
        return new Decision(accepted, offset, reason);
    }

    public static void writeChunk(DataOutputStream out, long offset, byte[] bytes, int length) throws IOException {
        if (length <= 0 || length > CHUNK_BYTES || length > bytes.length) throw new IOException("INVALID_CHUNK_LENGTH");
        CRC32 crc = new CRC32(); crc.update(bytes, 0, length);
        synchronized (out) {
            out.writeByte(TYPE_CHUNK); out.writeLong(offset); out.writeInt(length);
            out.write(bytes, 0, length); out.writeInt((int) crc.getValue()); out.flush();
        }
    }

    public static Chunk readChunk(DataInputStream in) throws IOException {
        int type = in.readUnsignedByte();
        if (type == TYPE_CANCEL) throw new RemoteCancelledException(in.readUTF());
        if (type != TYPE_CHUNK) throw new IOException("EXPECTED_CHUNK");
        long offset = in.readLong(); int length = in.readInt();
        if (offset < 0 || length <= 0 || length > CHUNK_BYTES) throw new IOException("INVALID_CHUNK");
        byte[] bytes = new byte[length]; in.readFully(bytes);
        int expectedCrc = in.readInt(); CRC32 crc = new CRC32(); crc.update(bytes);
        if ((int) crc.getValue() != expectedCrc) throw new IOException("CHUNK_CRC_MISMATCH");
        return new Chunk(offset, bytes);
    }

    public static void writeAck(DataOutputStream out, long nextOffset) throws IOException {
        synchronized (out) { out.writeByte(TYPE_ACK); out.writeLong(nextOffset); out.flush(); }
    }

    public static long readAck(DataInputStream in) throws IOException {
        expectType(in, TYPE_ACK); long offset = in.readLong();
        if (offset < 0) throw new IOException("INVALID_ACK"); return offset;
    }

    public static void writeComplete(DataOutputStream out, String sha256) throws IOException {
        synchronized (out) { out.writeByte(TYPE_COMPLETE); out.writeUTF(sha256); out.flush(); }
    }

    public static String readComplete(DataInputStream in) throws IOException {
        expectType(in, TYPE_COMPLETE); String hash = in.readUTF();
        if (!hash.matches("[0-9a-fA-F]{64}")) throw new IOException("INVALID_FINAL_HASH");
        return hash.toLowerCase(java.util.Locale.ROOT);
    }

    public static void writeResult(DataOutputStream out, boolean success, String message) throws IOException {
        synchronized (out) { out.writeByte(TYPE_RESULT); out.writeBoolean(success); out.writeUTF(bounded(message, 160)); out.flush(); }
    }

    public static Result readResult(DataInputStream in) throws IOException {
        expectType(in, TYPE_RESULT); return new Result(in.readBoolean(), in.readUTF());
    }

    public static void writeCancel(DataOutputStream out, String reason) throws IOException {
        synchronized (out) { out.writeByte(TYPE_CANCEL); out.writeUTF(bounded(reason, 160)); out.flush(); }
    }

    private static void expectType(DataInputStream in, int expected) throws IOException {
        int actual;
        try { actual = in.readUnsignedByte(); } catch (EOFException e) { throw e; }
        if (actual == TYPE_CANCEL) throw new RemoteCancelledException(in.readUTF());
        if (actual != expected) throw new IOException("UNEXPECTED_FRAME_" + actual);
    }

    private static String bounded(String value, int max) {
        if (value == null) return "";
        String s = value.replace('\n', ' ').replace('\r', ' ');
        return s.length() > max ? s.substring(0, max) : s;
    }

    public static final class RemoteCancelledException extends IOException {
        public RemoteCancelledException(String message) { super("REMOTE_CANCELLED: " + message); }
    }
}
