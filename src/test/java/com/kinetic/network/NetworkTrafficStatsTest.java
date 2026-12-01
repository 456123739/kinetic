package com.kinetic.network;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetworkTrafficStatsTest {
    @BeforeEach
    void resetCounters() {
        NetworkTrafficStats.reset();
    }

    @Test
    void countsPacketsAndBytesPerDirectionAndMessage() {
        NetworkTrafficStats.sent(2, 56);
        NetworkTrafficStats.sent(2, 56);
        NetworkTrafficStats.received(17, 23);

        var snapshot = NetworkTrafficStats.snapshot();
        assertEquals(2, snapshot.entries().size());

        var sent = snapshot.entries().get(0);
        assertEquals(2, sent.messageId());
        assertEquals(2, sent.sentPackets());
        assertEquals(112, sent.sentBytes());
        assertEquals(0, sent.receivedPackets());

        var received = snapshot.entries().get(1);
        assertEquals(17, received.messageId());
        assertEquals(1, received.receivedPackets());
        assertEquals(23, received.receivedBytes());
    }

    @Test
    void bothDirectionsForTheSameMessageAreIndependent() {
        NetworkTrafficStats.sent(2, 10);
        NetworkTrafficStats.received(2, 20);

        var entry = NetworkTrafficStats.snapshot().entries().get(0);
        assertEquals(1, entry.sentPackets());
        assertEquals(10, entry.sentBytes());
        assertEquals(1, entry.receivedPackets());
        assertEquals(20, entry.receivedBytes());
    }

    @Test
    void zeroOrNegativeByteSamplesAreIgnored() {
        NetworkTrafficStats.sent(5, 0);
        NetworkTrafficStats.received(5, -1);

        assertTrue(NetworkTrafficStats.snapshot().entries().isEmpty());
    }

    @Test
    void formatIncludesProtocolNameAndByteTotals() {
        NetworkTrafficStats.sent(2, 56);

        var text = NetworkTrafficStats.format();
        assertTrue(text.contains("id=2"), text);
        assertTrue(text.contains("SessionFullFragment"), text);
        assertTrue(text.contains("sent=1/56B"), text);
    }

    @Test
    void outOfRangeMessageIdIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> NetworkTrafficStats.sent(NetworkTrafficStats.MAX_MESSAGE_ID, 1));
        assertThrows(IllegalArgumentException.class,
                () -> NetworkTrafficStats.received(-1, 1));
    }

    @Test
    void resetClearsAllCounters() {
        NetworkTrafficStats.sent(3, 9);
        NetworkTrafficStats.reset();

        assertTrue(NetworkTrafficStats.snapshot().entries().isEmpty());
    }
}
