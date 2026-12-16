package com.filemind.nearby.core;

/** Requires a real receiver-side user decision before empty directories are created. */
public interface FolderDirectoryConsentHandler {
    boolean awaitExplicitConsent(FolderDirectoryManifest manifest,
                                 CancellationToken cancellation) throws InterruptedException;
}
