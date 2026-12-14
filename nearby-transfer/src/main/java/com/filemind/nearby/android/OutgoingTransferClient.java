package com.filemind.nearby.android;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import com.filemind.nearby.core.CancellationToken;
import com.filemind.nearby.core.OutgoingTransferSession;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Call send() on a worker thread. cancel() closes the socket to unblock pending reads. */
public final class OutgoingTransferClient {
    private volatile BluetoothSocket activeSocket;
    private volatile DataOutputStream activeOutput;
    private volatile CancellationToken activeCancellation;

    public void send(BluetoothAdapter adapter, BluetoothDevice device, UriTransferSource source,
                     CancellationToken cancellation, OutgoingTransferSession.ProgressListener progress)
            throws IOException {
        cancellation.throwIfCancelled();
        BluetoothSocket socket = BluetoothRfcomm.createClientSocket(adapter, device);
        activeSocket = socket; // Expose it before connect() so the UI can cancel a stalled pairing attempt.
        try {
            BluetoothRfcomm.connect(socket);
            try (BluetoothSocket closeable = socket;
                 DataInputStream in = new DataInputStream(socket.getInputStream());
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
                activeOutput = out; activeCancellation = cancellation;
                new OutgoingTransferSession().send(source.request(), source::openAgain,
                        in, out, cancellation, progress);
            }
        } finally {
            activeOutput = null; activeCancellation = null; activeSocket = null;
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    /** Explicit user cancel: sends a protocol cancel so the receiver discards its partial file. */
    public void cancel() {
        CancellationToken token = activeCancellation;
        if (token != null) token.cancel();
        DataOutputStream out = activeOutput;
        if (out != null) {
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
