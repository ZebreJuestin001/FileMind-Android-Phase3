package com.filemind.nearby.android;

import android.os.Handler;
import android.os.Looper;

import com.filemind.nearby.core.IncomingTransferSession;
import com.filemind.nearby.core.TransferRequest;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bridges the socket worker to an explicit receiver-side UI action. Timeout always rejects. */
public final class ReceiverConsentGate implements IncomingTransferSession.ConsentHandler {
    public interface UiListener { void onIncomingRequest(TransferRequest request, long resumeOffset, DecisionHandle decision); }
    public static final class DecisionHandle {
        private final CountDownLatch latch;
        private final AtomicBoolean decided;
        private volatile boolean accepted;
        private volatile Runnable onExpired;
        private final AtomicBoolean expired = new AtomicBoolean(false);
        private final AtomicBoolean expiryCallbackSent = new AtomicBoolean(false);
        private DecisionHandle(CountDownLatch latch, AtomicBoolean decided) { this.latch = latch; this.decided = decided; }
        public void accept() { decide(true); }
        public void reject() { decide(false); }
        public boolean isResolved() { return decided.get(); }
        public void setOnExpired(Runnable callback) {
            onExpired = callback;
            dispatchExpiryCallback();
        }
        private void decide(boolean value) {
            if (decided.compareAndSet(false, true)) { accepted = value; latch.countDown(); }
        }
        private void expire() {
            if (decided.compareAndSet(false, true)) {
                accepted = false;
                expired.set(true);
                latch.countDown();
            }
            dispatchExpiryCallback();
        }
        private void dispatchExpiryCallback() {
            Runnable callback = onExpired;
            if (expired.get() && callback != null && expiryCallbackSent.compareAndSet(false, true)) callback.run();
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final UiListener listener;
    private final long timeoutSeconds;

    public ReceiverConsentGate(UiListener listener) { this(listener, 60); }
    public ReceiverConsentGate(UiListener listener, long timeoutSeconds) {
        this.listener = listener; this.timeoutSeconds = Math.max(10, Math.min(120, timeoutSeconds));
    }

    @Override public boolean awaitExplicitConsent(TransferRequest metadata, long resumeOffset,
                                                  com.filemind.nearby.core.CancellationToken cancellation) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean decided = new AtomicBoolean(false);
        DecisionHandle handle = new DecisionHandle(latch, decided);
        if (listener == null) { handle.expire(); return false; }
        main.post(() -> {
            if (!handle.isResolved()) listener.onIncomingRequest(metadata, resumeOffset, handle);
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        try {
            while (true) {
                if (cancellation.isCancelled()) { handle.expire(); return false; }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) { handle.expire(); return false; }
                if (latch.await(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(250)), TimeUnit.NANOSECONDS)) {
                    return handle.accepted;
                }
            }
        } catch (InterruptedException e) {
            handle.expire();
            throw e;
        }
    }
}
