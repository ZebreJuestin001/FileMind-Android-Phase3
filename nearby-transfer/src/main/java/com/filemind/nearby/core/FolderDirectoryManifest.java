package com.filemind.nearby.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Immutable, bounded list of empty relative directories to recreate beneath the receiver's
 * explicitly selected destination root. File names and bytes are deliberately not included.
 */
public final class FolderDirectoryManifest {
    public static final int MAX_DIRECTORIES = 500;
    public static final int MAX_TOTAL_PATH_CHARS = 32768;

    private final List<String> paths;

    public FolderDirectoryManifest(List<String> paths) {
        if (paths == null) throw new IllegalArgumentException("DIRECTORY_MANIFEST_NULL");
        if (paths.size() > MAX_DIRECTORIES) throw new IllegalArgumentException("DIRECTORY_MANIFEST_TOO_MANY");
        List<String> copy = new ArrayList<>(paths.size());
        Set<String> unique = new HashSet<>();
        int totalChars = 0;
        for (String value : paths) {
            String path = TransferMetadata.sanitizeRelativePath(value);
            if (path.isEmpty()) throw new IllegalArgumentException("DIRECTORY_MANIFEST_EMPTY_PATH");
            String key = path.toLowerCase(java.util.Locale.ROOT);
            if (!unique.add(key)) throw new IllegalArgumentException("DIRECTORY_MANIFEST_DUPLICATE_PATH");
            totalChars += path.length();
            if (totalChars > MAX_TOTAL_PATH_CHARS) {
                throw new IllegalArgumentException("DIRECTORY_MANIFEST_TOO_LARGE");
            }
            copy.add(path);
        }
        copy.sort(Comparator.comparingInt(FolderDirectoryManifest::depth).thenComparing(String::compareTo));
        this.paths = Collections.unmodifiableList(copy);
    }

    public static FolderDirectoryManifest empty() {
        return new FolderDirectoryManifest(Collections.emptyList());
    }

    private static int depth(String path) {
        int result = 1;
        for (int i = 0; i < path.length(); i++) if (path.charAt(i) == '/') result++;
        return result;
    }

    public int size() { return paths.size(); }
    public boolean isEmpty() { return paths.isEmpty(); }
    public List<String> paths() { return paths; }
}
