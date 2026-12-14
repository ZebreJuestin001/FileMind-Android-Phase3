package com.filemind.nearby.android;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.util.UUID;

/** Secure RFCOMM socket factory shared by both FileMind peers. */
public final class BluetoothRfcomm {
    public static final String SERVICE_NAME = "FileMind Nearby Transfer";
    // Generate and freeze a project-specific UUID; both app installs must use the same value.
    public static final UUID SERVICE_UUID = UUID.fromString("b1e3c6a4-5f72-4d9c-8a31-6d0b7f2e91c4");
    private BluetoothRfcomm() {}

    public static BluetoothServerSocket listen(BluetoothAdapter adapter) throws IOException {
        if (adapter == null) throw new IOException("BLUETOOTH_UNAVAILABLE");
        return adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID);
    }

    public static BluetoothSocket createClientSocket(BluetoothAdapter adapter, BluetoothDevice device) throws IOException {
        if (adapter == null || device == null) throw new IOException("INVALID_DEVICE");
        try {
            adapter.cancelDiscovery(); // Discovery slows connection establishment.
            return device.createRfcommSocketToServiceRecord(SERVICE_UUID);
        } catch (SecurityException e) {
            throw new IOException("BLUETOOTH_CONNECT_PERMISSION_DENIED", e);
        }
    }

    public static void connect(BluetoothSocket socket) throws IOException {
        if (socket == null) throw new IOException("INVALID_SOCKET");
        try { socket.connect(); }
        catch (SecurityException e) { throw new IOException("BLUETOOTH_CONNECT_PERMISSION_DENIED", e); }
    }
}
