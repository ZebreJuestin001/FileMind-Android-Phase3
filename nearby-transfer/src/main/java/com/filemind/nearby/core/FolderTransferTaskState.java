package com.filemind.nearby.core;

/**
 * Pure state rules for durable folder-transfer jobs.
 *
 * A completed item is skipped on resume only when the SAF provider supplies a non-zero
 * last-modified timestamp and it is unchanged. Providers without that metadata are handled
 * conservatively: the item is sent again using its stable transfer ID, allowing the receiver
 * to validate any staged partial by SHA-256 after consent.
 */
public final class FolderTransferTaskState {
    public enum Task { READY, RUNNING, PAUSED, PARTIAL, COMPLETED, CANCELLED }
    public enum Item { PENDING, RUNNING, COMPLETED, REJECTED, INTERRUPTED, FAILED, CANCELLED, SKIPPED }

    private FolderTransferTaskState() {}

    public static boolean canResumeTask(String status) {
        return equals(status, Task.READY.name()) || equals(status, Task.PAUSED.name())
                || equals(status, Task.PARTIAL.name()) || equals(status, Task.CANCELLED.name());
    }

    public static boolean canResumeItem(String status) {
        return !equals(status, Item.COMPLETED.name()) && !equals(status, Item.SKIPPED.name());
    }

    public static boolean isSuccessfulTerminalItem(String status) {
        return equals(status, Item.COMPLETED.name()) || equals(status, Item.SKIPPED.name());
    }

    public static boolean canSkipCompletedItem(String status, long savedLastModified,
                                               long currentLastModified) {
        return equals(status, Item.COMPLETED.name()) && savedLastModified > 0
                && currentLastModified > 0 && savedLastModified == currentLastModified;
    }

    public static String taskStatusAfterRun(boolean allComplete, boolean backgroundPause,
                                            boolean explicitCancel) {
        if (allComplete) return Task.COMPLETED.name();
        if (backgroundPause) return Task.PAUSED.name();
        if (explicitCancel) return Task.CANCELLED.name();
        return Task.PARTIAL.name();
    }

    public static String itemStatusAfterInterruption(boolean backgroundPause, boolean explicitCancel) {
        if (backgroundPause) return Item.INTERRUPTED.name();
        if (explicitCancel) return Item.CANCELLED.name();
        return Item.FAILED.name();
    }

    private static boolean equals(String value, String expected) {
        return expected.equals(value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
