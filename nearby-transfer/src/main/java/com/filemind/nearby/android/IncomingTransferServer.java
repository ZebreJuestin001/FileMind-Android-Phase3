package com.filemind.nearby.android;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.Looper;

import com.filemind.nearby.core.CancellationToken;
import com.filemind.nearby.core.FolderDirectoryConsentHandler;
import com.filemind.nearby.core.FolderDirectoryManifest;
import com.filemind.nearby.core.IncomingTransferSession;
import com.filemind.nearby.core.TransferProtocol;
import com.filemind.nearby.core.TransferRequest;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** User-started, Activity-owned receiver. Stop it when the receive screen leaves foreground. */
public final class IncomingTransferServer implements AutoCloseable {
    public interface Listener {
        void onSessionStarted(String peerLabel);
        void onSessionFinished(String resultCode);
        void onProgress(long transferred, long total);
        void onError(String code, Throwable error);
        /** Called after the peer closes its connection and the server releases the session slot. */
        default void onSessionIdle() {}
    }

    private final BluetoothAdapter adapter;
    private final File stagingDirectory;
    private final IncomingTransferSession.ConsentHandler consent;
    private final FolderDirectoryConsentHandler directoryConsent;
    private final IncomingTransferSession.DestinationWriter destination;
    private final Listener listener;
    private final ExecutorService sessions = Executors.newSingleThreadExecutor();
    private final Set<BluetoothSocket> openSockets = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Set<CancellationToken> activeTokens = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean sessionBusy = new AtomicBoolean(false);
    private BluetoothServerSocket serverSocket;
    private Thread acceptThread;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable visibilityExpiry;

    public IncomingTransferServer(BluetoothAdapter adapter, File stagingDirectory,
                                  IncomingTransferSession.ConsentHandler consent,
                                  IncomingTransferSession.DestinationWriter destination,
                                  Listener listener) {
        this(adapter, stagingDirectory, consent, null, destination, listener);
    }

    public IncomingTransferServer(BluetoothAdapter adapter, File stagingDirectory,
                                  IncomingTransferSession.ConsentHandler consent,
                                  FolderDirectoryConsentHandler directoryConsent,
                                  IncomingTransferSession.DestinationWriter destination,
                                  Listener listener) {
        this.adapter = adapter; this.stagingDirectory = stagingDirectory;
        this.consent = consent; this.directoryConsent = directoryConsent;
        this.destination = destination; this.listener = listener;
    }

    /** Start only after the system discoverability dialog returns an approved duration. */
    public synchronized void startForVisibility(int grantedSeconds) throws IOException {
        if (grantedSeconds <= 0) throw new IOException("VISIBILITY_NOT_GRANTED");
        if (running.get()) return;
        serverSocket = BluetoothRfcomm.listen(adapter);
        running.set(true);
        acceptThread = new Thread(this::acceptLoop, "filemind-rfcomm-accept");
        acceptThread.start();
        int boundedSeconds = Math.max(1, Math.min(BluetoothVisibility.MAX_SECONDS, grantedSeconds));
        visibilityExpiry = this::expireVisibility;
        mainHandler.postDelayed(visibilityExpiry, boundedSeconds * 1000L);
    }

    /**
     * Stop accepting newly discovered peers when the visibility window expires, but do not
     * tear down a transfer that was already accepted. The active RFCOMM socket remains alive.
     */
    public synchronized void expireVisibility() {
        if (visibilityExpiry != null) mainHandler.removeCallbacks(visibilityExpiry);
        visibilityExpiry = null;
        running.set(false);
        if (serverSocket != null) try { serverSocket.close(); } catch (IOException ignored) {}
        serverSocket = null;
    }

    public boolean isAccepting() { return running.get(); }
    public boolean isSessionActive() { return sessionBusy.get(); }

    private void acceptLoop() {
        while (running.get()) {
            BluetoothSocket socket = null;
            // Capture the listener under the same monitor used by start/expire/close. The
            // field may become null immediately after visibility expires; the local socket
            // remains safe to call accept() on because expiry closes it to unblock the call.
            BluetoothServerSocket listeningSocket;
            synchronized (this) { listeningSocket = serverSocket; }
            if (listeningSocket == null || !running.get()) break;
            try {
                socket = listeningSocket.accept();
                if (socket == null) continue;
                if (!running.get()) { socket.close(); break; }
                if (!sessionBusy.compareAndSet(false, true)) {
                    socket.close(); // Only one pending consent dialog/transfer is allowed at a time.
                    continue;
                }
                openSockets.add(socket);
                BluetoothSocket accepted = socket;
                try { sessions.execute(() -> handle(accepted)); }
                catch (RejectedExecutionException e) {
                    sessionBusy.set(false); openSockets.remove(accepted);
                    try { accepted.close(); } catch (IOException ignored) {}
                    if (running.get()) listener.onError("SERVER_STOPPING", e);
                    break;
                }
            } catch (IOException e) {
                if (running.get()) listener.onError("ACCEPT_FAILED", e);
                break;
            } catch (SecurityException e) {
                if (running.get()) listener.onError("BLUETOOTH_PERMISSION_DENIED", e);
                break;
            }
        }
    }

    private void handle(BluetoothSocket socket) {
        CancellationToken token = new CancellationToken();
        try (BluetoothSocket closeable = socket;
             DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
            String peerLabel = "Nearby device";
            try { String n = socket.getRemoteDevice().getName(); if (n != null && !n.trim().isEmpty()) peerLabel = n; }
            catch (SecurityException ignored) {}
            IncomingTransferSession session = new IncomingTransferSession(stagingDirectory, 1024L * 1024L);
            activeTokens.add(token);

            // A single secure RFCOMM connection can carry several independent file requests.
            // This keeps a batch alive after the discoverability window expires, while every
            // file still passes through its own explicit consent gate and integrity checks.
            while (!Thread.currentThread().isInterrupted()) {
                final TransferProtocol.IncomingFrame frame;
                try {
                    frame = TransferProtocol.readIncomingFrame(in);
                } catch (EOFException peerClosed) {
                    break; // Normal end of a completed batch, or a link loss at a frame boundary.
                } catch (IOException malformedRequest) {
                    listener.onError(classify(malformedRequest), malformedRequest);
                    break;
                }

                listener.onSessionStarted(peerLabel);
                if (frame.isDirectoryManifest()) {
                    FolderDirectoryManifest manifest = frame.directoryManifest;
                    try {
                        boolean accepted = directoryConsent != null
                                && directoryConsent.awaitExplicitConsent(manifest, token);
                        if (token.isCancelled()) throw new CancellationToken.TransferCancelledException();
                        if (!accepted) {
                            TransferProtocol.writeFolderDirectoryManifestResult(out, false,
                                    "USER_DECLINED_OR_TIMEOUT");
                            listener.onSessionFinished("DIRECTORIES_REJECTED");
                            continue;
                        }
                        int completedDirectories = destination.createDirectories(manifest, token);
                        if (completedDirectories != manifest.size()) {
                            throw new IOException("DIRECTORY_MANIFEST_COUNT_MISMATCH");
                        }
                        TransferProtocol.writeFolderDirectoryManifestResult(out, true,
                                completedDirectories, "OK");
                        listener.onSessionFinished("DIRECTORIES_CREATED");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        listener.onError("SESSION_INTERRUPTED", e);
                        listener.onSessionFinished("INTERRUPTED");
                        break;
                    } catch (IOException e) {
                        try {
                            TransferProtocol.writeFolderDirectoryManifestResult(out, false, 0,
                                    safeMessage(e));
                        } catch (IOException ignored) {}
                        listener.onError(classify(e), e);
                        listener.onSessionFinished("DIRECTORY_CREATE_FAILED");
                        continue;
                    }
                    continue;
                }

                TransferRequest request = frame.request;
                try {
                    IncomingTransferSession.Outcome outcome = session.receive(request, in, out,
                            consent, destination, token, listener::onProgress);
                    listener.onSessionFinished(outcome.name());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    listener.onError("SESSION_INTERRUPTED", e);
                    listener.onSessionFinished("INTERRUPTED");
                    break;
                } catch (IOException e) {
                    String result = classify(e);
                    listener.onError(result, e);
                    listener.onSessionFinished(result);
                    break; // Only explicit protocol-level result frames are recoverable per file.
                }
            }
        } catch (IOException e) {
            listener.onError(classify(e), e);
        } finally {
            activeTokens.remove(token);
            openSockets.remove(socket);
            sessionBusy.set(false);
            listener.onSessionIdle();
        }
    }

    /** Explicit receiver-side cancel: closes active sockets and marks sessions to discard partial data. */
    public void cancelActive() {
        for (CancellationToken token : activeTokens) token.cancel();
        for (BluetoothSocket socket : openSockets) try { socket.close(); } catch (IOException ignored) {}
    }

    private static String safeMessage(IOException e) {
        String message = e.getMessage();
        return message == null ? e.getClass().getSimpleName()
                : message.substring(0, Math.min(120, message.length()));
    }

    private static String classify(IOException e) {
        if (e instanceof EOFException) return "INTERRUPTED";
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (m.contains("REMOTE_CANCELLED") || m.contains("TRANSFER_CANCELLED")) return "CANCELLED";
        if (m.contains("SHA256") || m.contains("HASH") || m.contains("CRC")) return "CHECKSUM_FAILED";
        if (m.contains("STORAGE")) return "STORAGE_INSUFFICIENT";
        if (m.contains("PERMISSION")) return "PERMISSION_DENIED";
        if (m.contains("INTERRUPT")) return "INTERRUPTED";
        if (m.contains("SAVE_FAILED") || m.contains("DESTINATION")) return "SAVE_FAILED";
        if (m.contains("SOURCE")) return "SOURCE_UNAVAILABLE";
        return "TRANSFER_INTERRUPTED_OR_FAILED";
    }

    @Override public synchronized void close() {
        if (visibilityExpiry != null) mainHandler.removeCallbacks(visibilityExpiry);
        visibilityExpiry = null;
        running.set(false);
        if (serverSocket != null) try { serverSocket.close(); } catch (IOException ignored) {}
        serverSocket = null;
        for (BluetoothSocket socket : openSockets) try { socket.close(); } catch (IOException ignored) {}
        openSockets.clear();
        // Closing the screen is an interruption, not a user cancel: leave validated chunks for resume.
        sessions.shutdownNow();
        if (acceptThread != null) acceptThread.interrupt();
        acceptThread = null;
    }
}
