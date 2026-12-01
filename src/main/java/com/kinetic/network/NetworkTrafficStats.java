package com.kinetic.network;

import com.kinetic.network.protocol.ProtocolMessages;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Process-local traffic counters keyed by protocol message id.
 *
 * <p>This is a measurement seam, not a policy: it never delays, drops, coalesces or reorders a
 * frame. Sent bytes count the encoded KINETIC frame (excluding the Forge channel envelope and
 * Netty/TCP headers); received bytes count the payload length handed to the decoder.
 */
public final class NetworkTrafficStats {
    public static final int MAX_MESSAGE_ID = 128;

    private static final AtomicLongArray SENT_PACKETS = new AtomicLongArray(MAX_MESSAGE_ID);
    private static final AtomicLongArray SENT_BYTES = new AtomicLongArray(MAX_MESSAGE_ID);
    private static final AtomicLongArray RECEIVED_PACKETS = new AtomicLongArray(MAX_MESSAGE_ID);
    private static final AtomicLongArray RECEIVED_BYTES = new AtomicLongArray(MAX_MESSAGE_ID);

    private NetworkTrafficStats() {
    }

    public static void sent(int messageId, int frameBytes) {
        requireId(messageId);
        if (frameBytes <= 0) {
            return;
        }
        SENT_PACKETS.incrementAndGet(messageId);
        SENT_BYTES.addAndGet(messageId, frameBytes);
    }

    public static void received(int messageId, int bytes) {
        requireId(messageId);
        if (bytes <= 0) {
            return;
        }
        RECEIVED_PACKETS.incrementAndGet(messageId);
        RECEIVED_BYTES.addAndGet(messageId, bytes);
    }

    public static Snapshot snapshot() {
        var entries = new ArrayList<Entry>();
        for (var id = 0; id < MAX_MESSAGE_ID; id++) {
            var sentPackets = SENT_PACKETS.get(id);
            var sentBytes = SENT_BYTES.get(id);
            var receivedPackets = RECEIVED_PACKETS.get(id);
            var receivedBytes = RECEIVED_BYTES.get(id);
            if (sentPackets != 0 || receivedPackets != 0) {
                entries.add(new Entry(id, sentPackets, sentBytes,
                        receivedPackets, receivedBytes));
            }
        }
        entries.sort(Comparator.comparingInt(Entry::messageId));
        return new Snapshot(List.copyOf(entries));
    }

    public static void reset() {
        for (var id = 0; id < MAX_MESSAGE_ID; id++) {
            SENT_PACKETS.set(id, 0);
            SENT_BYTES.set(id, 0);
            RECEIVED_PACKETS.set(id, 0);
            RECEIVED_BYTES.set(id, 0);
        }
    }

    public static String format() {
        var snapshot = snapshot();
        var builder = new StringBuilder("KINETIC netstats: messages=")
                .append(snapshot.entries().size());
        for (var entry : snapshot.entries()) {
            builder.append('\n')
                    .append("id=").append(entry.messageId())
                    .append(" name=").append(nameOf(entry.messageId()))
                    .append(" sent=").append(entry.sentPackets())
                    .append('/').append(entry.sentBytes()).append('B')
                    .append(" recv=").append(entry.receivedPackets())
                    .append('/').append(entry.receivedBytes()).append('B');
        }
        return builder.toString();
    }

    private static String nameOf(int messageId) {
        return ProtocolMessages.REGISTRY.find(messageId)
                .map(spec -> spec.messageType().getSimpleName())
                .orElse("unknown");
    }

    private static void requireId(int messageId) {
        if (messageId < 0 || messageId >= MAX_MESSAGE_ID) {
            throw new IllegalArgumentException("Message id outside counter range: " + messageId);
        }
    }

    public record Entry(int messageId, long sentPackets, long sentBytes,
                        long receivedPackets, long receivedBytes) {
    }

    public record Snapshot(List<Entry> entries) {
        public Snapshot {
            entries = List.copyOf(entries);
        }
    }
}
