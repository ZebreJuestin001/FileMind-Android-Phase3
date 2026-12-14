package com.filemind.nearby.android;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import java.util.HashSet;
import java.util.Set;

/** Foreground-screen-only Classic Bluetooth discovery. */
public final class BluetoothDiscoveryController {
    public interface Listener {
        void onDeviceFound(BluetoothDevice device, String displayName);
        void onDiscoveryFinished();
        void onError(String code);
    }

    private final Context appContext;
    private final BluetoothAdapter adapter;
    private BroadcastReceiver receiver;
    private boolean registered;
    private final Set<String> seen = new HashSet<>();

    public BluetoothDiscoveryController(Context context, BluetoothAdapter adapter) {
        this.appContext = context.getApplicationContext(); this.adapter = adapter;
    }

    public synchronized boolean start(Listener listener) {
        if (adapter == null) { listener.onError("BLUETOOTH_UNAVAILABLE"); return false; }
        if (receiver != null) stop();
        seen.clear();
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                    BluetoothDevice device;
                    try {
                        if (Build.VERSION.SDK_INT >= 33) device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                        else device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                        if (device == null) return;
                        String address = device.getAddress();
                        if (address != null && seen.add(address)) {
                            String name;
                            try { name = device.getName(); } catch (SecurityException e) { name = null; }
                            listener.onDeviceFound(device, (name == null || name.trim().isEmpty()) ? "Nearby device" : name);
                        }
                    } catch (SecurityException e) { listener.onError("BLUETOOTH_CONNECT_PERMISSION_DENIED"); }
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                    listener.onDiscoveryFinished();
                }
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            else appContext.registerReceiver(receiver, filter);
            registered = true;
            if (!adapter.startDiscovery()) { listener.onError("DISCOVERY_START_FAILED"); stop(); return false; }
            return true;
        } catch (SecurityException e) {
            listener.onError("BLUETOOTH_PERMISSION_DENIED"); stop(); return false;
        } catch (RuntimeException e) {
            listener.onError("DISCOVERY_UNAVAILABLE"); stop(); return false;
        }
    }

    public synchronized void stop() {
        try { if (adapter != null && adapter.isDiscovering()) adapter.cancelDiscovery(); }
        catch (SecurityException ignored) {}
        if (registered && receiver != null) {
            try { appContext.unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
        }
        registered = false; receiver = null;
    }
}
