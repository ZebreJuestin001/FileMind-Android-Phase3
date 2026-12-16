package com.filemind.nearby.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Produces safe, collision-resistant flat names for files discovered inside a folder tree. */
public final class FolderTransferNames {
    public static final int MAX_DEPTH = 16;
    private static final int MAX_NAME_LENGTH = 180;

    private FolderTransferNames() {}

    /**
     * Flattens a relative directory path into a filename (for example,
     * "photos/2026/image.jpg" becomes "photos__2026__image.jpg").
     *
     * usedKeys stores lowercase names so collisions are detected consistently across providers.
     */
    public static String allocate(String relativeDirectory, String fileName, Set<String> usedKeys) {
        Objects.requireNonNull(usedKeys, "usedKeys");
        String candidate = flatten(relativeDirectory, fileName);
        if (usedKeys.add(key(candidate))) return candidate;

        int dot = candidate.lastIndexOf('.');
        String base = dot > 0 ? candidate.substring(0, dot) : candidate;
        String extension = dot > 0 ? candidate.substring(dot) : "";
        for (int suffix = 1; suffix < 10000; suffix++) {
            String marker = " (" + suffix + ")";
            int maxExtension = Math.max(0, MAX_NAME_LENGTH - marker.length() - 1);
            String safeExtension = extension.length() > maxExtension
                    ? extension.substring(extension.length() - maxExtension) : extension;
            int maxBase = Math.max(1, MAX_NAME_LENGTH - marker.length() - safeExtension.length());
            String shortBase = base.length() > maxBase ? base.substring(0, maxBase) : base;
            String next = shortBase + marker + safeExtension;
            if (usedKeys.add(key(next))) return next;
        }
        throw new IllegalArgumentException("FOLDER_FILENAME_COLLISION_LIMIT");
    }

    public static String flatten(String relativeDirectory, String fileName) {
        List<String> segments = new ArrayList<>();
        if (relativeDirectory != null) {
            String normalized = relativeDirectory.replace('\\\\', '/');
            for (String part : normalized.split("/")) {
                if (part == null || part.trim().isEmpty()) continue;
                segments.add(TransferMetadata.sanitizeFileName(part));
            }
        }
        String leaf = TransferMetadata.sanitizeFileName(fileName);
        StringBuilder prefix = new StringBuilder();
        for (String segment : segments) {
            if (prefix.length() > 0) prefix.append("__");
            prefix.append(segment);
        }
        if (prefix.length() == 0) return leaf;
        int availablePrefix = MAX_NAME_LENGTH - leaf.length() - 2;
        if (availablePrefix <= 0) return leaf;
        String safePrefix = prefix.length() > availablePrefix
                ? prefix.substring(0, availablePrefix) : prefix.toString();
        return TransferMetadata.sanitizeFileName(safePrefix + "__" + leaf);
    }

    private static String key(String value) {
        return value.toLowerCase(Locale.ROOT);
    }
}
