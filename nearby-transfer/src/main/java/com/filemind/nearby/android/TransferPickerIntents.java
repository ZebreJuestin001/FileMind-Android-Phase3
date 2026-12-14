package com.filemind.nearby.android;

import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;

/** System picker intents: no broad storage permission is required. */
public final class TransferPickerIntents {
    private TransferPickerIntents() {}

    public static Intent openOneFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        return i;
    }

    public static Intent chooseReceiveDirectory() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        return i;
    }

    public static void persistReadGrant(ContentResolver resolver, Intent result) {
        if (result == null || result.getData() == null) return;
        int flags = result.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try { resolver.takePersistableUriPermission(result.getData(), flags); }
        catch (SecurityException ignored) { /* Provider may not offer persistable grants. */ }
    }

    public static Uri selectedUri(Intent result) { return result == null ? null : result.getData(); }
}
