package com.filemind.nearby.core;

public final class TransferException extends Exception {
    public enum Reason { BLUETOOTH_UNAVAILABLE, PERMISSION_DENIED, PAIRING_FAILED, CONNECTION_FAILED,
        USER_REJECTED, TIMEOUT, INTERRUPTED, STORAGE_INSUFFICIENT, CHECKSUM_FAILED, SAVE_FAILED, CANCELLED, UNKNOWN }
    public final Reason reason;
    public TransferException(Reason reason, String message, Throwable cause) { super(message, cause); this.reason = reason; }
    public TransferException(Reason reason, String message) { this(reason, message, null); }
}
