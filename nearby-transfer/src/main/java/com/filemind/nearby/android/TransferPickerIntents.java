package com.filemind.nearby.android;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** System picker intents: no broad storage permission is required. */
public final class TransferPickerIntents {
    private TransferPickerIntents() {}

    public static Intent openOneFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        return i;
    }

    /** Opens the system document picker with multi-select enabled. */
    public static Intent openMultipleFiles() {
        Intent i = openOneFile();
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        return i;
    }

    /** Returns selected URIs in picker order, de-duplicating data/ClipData overlap. */
    public static List<Uri> selectedUris(Intent result) {
        LinkedHashSet<Uri> unique = new LinkedHashSet<>();
        if (result == null) return new ArrayList<>();
        ClipData clip = result.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) unique.add(uri);
            }
        }
        if (result.getData() != null) unique.add(result.getData());
        return new ArrayList<>(unique);
    }

    /** Selects a folder to scan as a transfer source; read-only access is sufficient. */
    public static Intent chooseSourceDirectory() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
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
        persistReadGrants(resolver, result);
    }

    /** Persists the read grant for every item returned by a multi-select document picker. */
    public static void persistReadGrants(ContentResolver resolver, Intent result) {
        if (result == null) return;
        int flags = result.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return;
        for (Uri uri : selectedUris(result)) {
            try { resolver.takePersistableUriPermission(uri, flags); }
            catch (SecurityException ignored) { /* Provider may not offer persistable grants. */ }
        }
    }

    public static Uri selectedUri(Intent result) {
        List<Uri> uris = selectedUris(result);
        return uris.isEmpty() ? null : uris.get(0);
    }
}
