package com.filemind.nearby.android;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import com.filemind.nearby.core.CancellationToken;
import com.filemind.nearby.core.FolderDirectoryManifest;
import com.filemind.nearby.core.TransferProtocol;
import com.filemind.nearby.core.OutgoingTransferSession;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

/** Call send() on a worker thread. cancel() closes the socket to unblock pending reads. */
public final class OutgoingTransferClient {
    private volatile BluetoothSocket activeSocket;
    private volatile DataOutputStream activeOutput;
    private volatile CancellationToken activeCancellation;
    private volatile boolean sessionActive;

    public void send(BluetoothAdapter adapter, BluetoothDevice device, UriTransferSource source,
                     CancellationToken cancellation, OutgoingTransferSession.ProgressListener progress)
            throws IOException {
        cancellation.throwIfCancelled();
        BluetoothSocket socket = BluetoothRfcomm.createClientSocket(adapter, device);
        activeSocket = socket; // Expose it before connect() so the UI can cancel a stalled pairing attempt.
        activeCancellation = cancellation;
        try {
            cancellation.throwIfCancelled();
            BluetoothRfcomm.connect(socket);
            cancellation.throwIfCancelled();
            try (BluetoothSocket closeable = socket;
                 DataInputStream in = new DataInputStream(socket.getInputStream());
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
                activeOutput = out;
                sessionActive = true;
                try {
                    new OutgoingTransferSession().send(source.request(), source::openAgain,
                            in, out, cancellation, progress);
                } finally {
                    sessionActive = false;
                }
            }
        } finally {
            activeOutput = null; activeCancellation = null; activeSocket = null;
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    public interface BatchListener {
        void onFileStarted(int index, int count, UriTransferSource source);
        void onFileProgress(int index, int count, long transferred, long total);
        void onFileFinished(int index, int count, UriTransferSource source, String resultCode, String message);
        default void onDirectoryManifestFinished(int requested, int completed,
                                                 String resultCode, String message) {}
    }

    /**
     * Sends a sequential batch over one secure RFCOMM connection. Each file remains an
     * independent request and requires a fresh receiver approval before its source is opened.
     * Only explicit remote result frames are recoverable; transport/source errors stop the queue.
     */
    public void sendBatch(BluetoothAdapter adapter, BluetoothDevice device, List<UriTransferSource> sources,
                          CancellationToken cancellation, BatchListener listener) throws IOException {
        sendBatch(adapter, device, sources, FolderDirectoryManifest.empty(), cancellation, listener);
    }

    /**
     * Sends an optional, separately approved empty-directory manifest before the existing
     * per-file consent queue. A directory-only folder is a valid batch.
     */
    public void sendBatch(BluetoothAdapter adapter, BluetoothDevice device, List<UriTransferSource> sources,
                          FolderDirectoryManifest directoryManifest, CancellationToken cancellation,
                          BatchListener listener) throws IOException {
        if (sources == null) throw new IOException("BATCH_NULL_SOURCES");
        if ((directoryManifest == null || directoryManifest.isEmpty()) && sources.isEmpty()) {
            throw new IOException("BATCH_EMPTY");
        }
        cancellation.throwIfCancelled();
        BluetoothSocket socket = BluetoothRfcomm.createClientSocket(adapter, device);
        activeSocket = socket;
        activeCancellation = cancellation;
        try {
            cancellation.throwIfCancelled();
            BluetoothRfcomm.connect(socket);
            cancellation.throwIfCancelled();
            try (BluetoothSocket closeable = socket;
                 DataInputStream in = new DataInputStream(socket.getInputStream());
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
                activeOutput = out;
                if (directoryManifest != null && !directoryManifest.isEmpty()) {
                    cancellation.throwIfCancelled();
                    TransferProtocol.writeFolderDirectoryManifest(out, directoryManifest);
                    TransferProtocol.Decision directoryDecision =
                            TransferProtocol.readFolderDirectoryManifestResult(in);
                    if (!directoryDecision.accepted) {
                        if (listener != null) listener.onDirectoryManifestFinished(
                                directoryManifest.size(), 0, "REJECTED", directoryDecision.reason);
                        throw new IOException("FOLDER_DIRECTORIES_REJECTED: " + directoryDecision.reason);
                    }
                    if (directoryDecision.resumeOffset != directoryManifest.size()) {
                        if (listener != null) listener.onDirectoryManifestFinished(
                                directoryManifest.size(), (int) directoryDecision.resumeOffset,
                                "FAILED", "FOLDER_DIRECTORY_COUNT_MISMATCH");
                        throw new IOException("FOLDER_DIRECTORY_COUNT_MISMATCH");
                    }
                    if (listener != null) listener.onDirectoryManifestFinished(
                            directoryManifest.size(), (int) directoryDecision.resumeOffset, "COMPLETED", "");
                }
                for (int i = 0; i < sources.size(); i++) {
                    cancellation.throwIfCancelled();
                    final int index = i;
                    UriTransferSource source = sources.get(index);
                    if (source == null) throw new IOException("BATCH_NULL_SOURCE");
                    if (listener != null) listener.onFileStarted(index, sources.size(), source);
                    sessionActive = true;
                    try {
                        new OutgoingTransferSession().send(source.request(), source::openAgain, in, out,
                                cancellation, (done, total) -> {
                                    if (listener != null) listener.onFileProgress(index, sources.size(), done, total);
                                });
                        sessionActive = false;
                        if (listener != null) listener.onFileFinished(index, sources.size(), source, "COMPLETED", "");
                    } catch (OutgoingTransferSession.TransferRejectedException e) {
                        sessionActive = false;
                        if (listener != null) listener.onFileFinished(index, sources.size(), source,
                                classifyRemoteRejection(e.getMessage()), e.getMessage());
                    } catch (IOException e) {
                        String message = e.getMessage() == null ? "" : e.getMessage();
                        if (message.startsWith("RECEIVER_VERIFY_OR_SAVE_FAILED:")) {
                            sessionActive = false;
                            if (listener != null) listener.onFileFinished(index, sources.size(), source,
                                    classifyRemoteResult(message), message);
                        } else {
                            throw e;
                        }
                    } finally {
                        sessionActive = false;
                    }
                }
            }
        } finally {
            sessionActive = false;
            activeOutput = null;
            activeCancellation = null;
            activeSocket = null;
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private static String classifyRemoteRejection(String message) {
        String value = message == null ? "" : message.toUpperCase(java.util.Locale.ROOT);
        if (value.contains("STORAGE")) return "STORAGE_INSUFFICIENT";
        return "REJECTED";
    }

    private static String classifyRemoteResult(String message) {
        String value = message == null ? "" : message.toUpperCase(java.util.Locale.ROOT);
        if (value.contains("STORAGE")) return "STORAGE_INSUFFICIENT";
        if (value.contains("SHA256") || value.contains("HASH") || value.contains("CRC")) return "CHECKSUM_FAILED";
        if (value.contains("SAVE_FAILED") || value.contains("DESTINATION")) return "SAVE_FAILED";
        return "REMOTE_FAILED";
    }

    /** Explicit user cancel: sends a protocol cancel so the receiver discards its partial file. */
    public void cancel() {
        CancellationToken token = activeCancellation;
        if (token != null) token.cancel();
        DataOutputStream out = activeOutput;
        if (sessionActive && out != null) {
            try { com.filemind.nearby.core.TransferProtocol.writeCancel(out, "USER_CANCELLED"); }
            catch (IOException ignored) {}
        }
        closeActiveSocket();
    }

    /** App backgrounding is an interruption, not an explicit cancel: keep the receiver's ACKed prefix. */
    public void pauseForBackground() {
        CancellationToken token = activeCancellation;
        if (token != null) token.cancel();
        closeActiveSocket();
    }

    private void closeActiveSocket() {
        BluetoothSocket socket = activeSocket;
        if (socket != null) try { socket.close(); } catch (IOException ignored) {}
    }
}
