package com.filemind.nearby.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable, bounded plan for a sequential batch of independent file transfers.
 *
 * Each request still uses the existing single-file protocol and requires its own
 * receiver approval. The batch is an application-level queue, not a new wire protocol.
 */
public final class TransferBatch {
    public static final int MAX_FILES = 100;

    private final List<TransferRequest> requests;
    private final long totalBytes;

    public TransferBatch(List<TransferRequest> requests) {
        Objects.requireNonNull(requests, "requests");
        if (requests.isEmpty()) throw new IllegalArgumentException("BATCH_EMPTY");
        if (requests.size() > MAX_FILES) throw new IllegalArgumentException("BATCH_TOO_MANY_FILES");

        List<TransferRequest> copy = new ArrayList<>(requests.size());
        Set<String> ids = new HashSet<>();
        long total = 0L;
        for (TransferRequest request : requests) {
            Objects.requireNonNull(request, "request");
            if (!ids.add(request.transferId)) throw new IllegalArgumentException("BATCH_DUPLICATE_TRANSFER_ID");
            if (Long.MAX_VALUE - total < request.sizeBytes) throw new IllegalArgumentException("BATCH_SIZE_OVERFLOW");
            total += request.sizeBytes;
            copy.add(request);
        }
        this.requests = Collections.unmodifiableList(copy);
        this.totalBytes = total;
    }

    public int size() { return requests.size(); }
    public long totalBytes() { return totalBytes; }
    public TransferRequest get(int index) { return requests.get(index); }
    public List<TransferRequest> asList() { return requests; }
}
