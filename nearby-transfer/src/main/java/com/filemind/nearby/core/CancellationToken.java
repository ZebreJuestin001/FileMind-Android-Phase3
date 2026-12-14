package com.filemind.nearby.core;

import java.util.concurrent.atomic.AtomicBoolean;

public final class CancellationToken {
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    public void cancel() { cancelled.set(true); }
    public boolean isCancelled() { return cancelled.get(); }
    public void throwIfCancelled() throws TransferCancelledException {
        if (isCancelled()) throw new TransferCancelledException();
    }
    public static final class TransferCancelledException extends java.io.IOException {
        public TransferCancelledException() { super("TRANSFER_CANCELLED"); }
    }
}
