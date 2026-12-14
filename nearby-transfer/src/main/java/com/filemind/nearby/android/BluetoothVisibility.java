package com.filemind.nearby.android;

import android.bluetooth.BluetoothAdapter;
import android.content.Intent;

/** Call only from the user's explicit "Turn on receive visibility" action. */
public final class BluetoothVisibility {
    public static final int DEFAULT_SECONDS = 120;
    public static final int MAX_SECONDS = 300;
    private BluetoothVisibility() {}

    public static Intent enableBluetoothIntent() {
        return new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
    }

    public static Intent createUserApprovalIntent(int requestedSeconds) {
        int seconds = Math.max(30, Math.min(MAX_SECONDS, requestedSeconds));
        Intent intent = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        intent.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, seconds);
        return intent;
    }
}
