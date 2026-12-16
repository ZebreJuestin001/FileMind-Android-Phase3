package com.filemind.nearby.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/** Sender-side RFCOMM protocol. The only pre-consent payload is TransferMetadata. */
public final class OutgoingTransferSession {
    public interface ProgressListener { void onProgress(long transferred, long total); }

    public void send(InputStream source, DataInputStream in, DataOutputStream out,
                     TransferMetadata metadata, CancellationToken cancellation,
                     ProgressListener progress) throws IOException {
        Objects.requireNonNull(source); Objects.requireNonNull(in); Objects.requireNonNull(out);
        Objects.requireNonNull(metadata); Objects.requireNonNull(cancellation);
        cancellation.throwIfCancelled();
        TransferProtocol.writeRequest(out, metadata);
        TransferProtocol.Decision approval = TransferProtocol.readApproval(in);
        if (!approval.accepted) throw new TransferRejectedException(approval.reason);
        TransferProtocol.writeHash(out, metadata.sha256);
        TransferProtocol.Decision decision = TransferProtocol.readResumeDecision(in, metadata.sizeBytes);
        if (!decision.accepted) throw new TransferRejectedException(decision.reason);

        long offset = decision.resumeOffset;
        skipFully(source, offset);
        if (progress != null) progress.onProgress(offset, metadata.sizeBytes);
        byte[] buffer = new byte[TransferProtocol.CHUNK_BYTES];
        while (offset < metadata.sizeBytes) {
            cancellation.throwIfCancelled();
            int wanted = (int) Math.min(buffer.length, metadata.sizeBytes - offset);
            int count = readAtMost(source, buffer, wanted);
            if (count <= 0) throw new IOException("SOURCE_ENDED_EARLY");
            TransferProtocol.writeChunk(out, offset, buffer, count);
            long ack = TransferProtocol.readAck(in);
            long expected = offset + count;
            if (ack != expected) throw new IOException("ACK_OFFSET_MISMATCH");
            offset = ack;
            if (progress != null) progress.onProgress(offset, metadata.sizeBytes);
        }
        if (source.read() != -1) throw new IOException("SOURCE_GREW_DURING_TRANSFER");
        cancellation.throwIfCancelled();
        TransferProtocol.writeComplete(out, metadata.sha256);
        TransferProtocol.Result result = TransferProtocol.readResult(in);
        if (!result.success) throw new IOException("RECEIVER_VERIFY_OR_SAVE_FAILED: " + result.message);
    }


    public interface SourceProvider { InputStream open() throws IOException; }

    /**
     * Privacy-first send path. The provider is not invoked until the receiver has explicitly
     * approved the request. The source is opened once to hash and again to stream; the receiver
     * verifies the final bytes, so source changes between passes fail closed.
     */
    public void send(TransferRequest request, SourceProvider provider, DataInputStream in,
                     DataOutputStream out, CancellationToken cancellation,
                     ProgressListener progress) throws IOException {
        Objects.requireNonNull(request); Objects.requireNonNull(provider);
        Objects.requireNonNull(in); Objects.requireNonNull(out); Objects.requireNonNull(cancellation);
        cancellation.throwIfCancelled();
        TransferProtocol.writeRequest(out, request);
        TransferProtocol.Decision approval = TransferProtocol.readApproval(in);
        if (!approval.accepted) throw new TransferRejectedException(approval.reason);

        final String hash;
        try (InputStream digestSource = provider.open()) {
            if (digestSource == null) throw new IOException("SOURCE_UNAVAILABLE");
            hash = TransferDigest.sha256(digestSource, cancellation, request.sizeBytes);
        }
        TransferMetadata metadata = new TransferMetadata(request.transferId, request.fileName,
                request.mimeType, request.sizeBytes, hash, request.relativePath);
        TransferProtocol.writeHash(out, hash);
        TransferProtocol.Decision decision = TransferProtocol.readResumeDecision(in, metadata.sizeBytes);
        if (!decision.accepted) throw new TransferRejectedException(decision.reason);

        try (InputStream source = provider.open()) {
            if (source == null) throw new IOException("SOURCE_UNAVAILABLE");
            long offset = decision.resumeOffset;
            skipFully(source, offset);
            if (progress != null) progress.onProgress(offset, metadata.sizeBytes);
            byte[] buffer = new byte[TransferProtocol.CHUNK_BYTES];
            while (offset < metadata.sizeBytes) {
                cancellation.throwIfCancelled();
                int wanted = (int) Math.min(buffer.length, metadata.sizeBytes - offset);
                int count = readAtMost(source, buffer, wanted);
                if (count <= 0) throw new IOException("SOURCE_ENDED_EARLY");
                TransferProtocol.writeChunk(out, offset, buffer, count);
                long ack = TransferProtocol.readAck(in);
                long expected = offset + count;
                if (ack != expected) throw new IOException("ACK_OFFSET_MISMATCH");
                offset = ack;
                if (progress != null) progress.onProgress(offset, metadata.sizeBytes);
            }
            if (source.read() != -1) throw new IOException("SOURCE_GREW_DURING_TRANSFER");
        }
        cancellation.throwIfCancelled();
        TransferProtocol.writeComplete(out, metadata.sha256);
        TransferProtocol.Result result = TransferProtocol.readResult(in);
        if (!result.success) throw new IOException("RECEIVER_VERIFY_OR_SAVE_FAILED: " + result.message);
    }

    private static int readAtMost(InputStream in, byte[] buffer, int wanted) throws IOException {
        int total = 0;
        while (total < wanted) {
            int n = in.read(buffer, total, wanted - total);
            if (n < 0) break;
            if (n == 0) continue;
            total += n;
        }
        return total;
    }

    private static void skipFully(InputStream in, long count) throws IOException {
        long remaining = count;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) { remaining -= skipped; continue; }
            if (in.read() == -1) throw new IOException("SOURCE_SHORTER_THAN_RESUME_OFFSET");
            remaining--;
        }
    }

    public static final class TransferRejectedException extends IOException {
        public TransferRejectedException(String reason) { super("RECEIVER_REJECTED: " + reason); }
    }
}
