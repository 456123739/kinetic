package com.kinetic.network.forge;

import com.kinetic.model.domain.Hash256;
import com.kinetic.network.protocol.StarredModelSnapshots;
import com.kinetic.proto.network.StarredModelsSnapshot;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class ControlHandlerTest {
    @Test
    void absentStarredModelHashesAreAnEmptySet() {
        var snapshot = StarredModelSnapshots.create(Set.of());

        assertEquals(0, snapshot.modelHashes().size());
        assertEquals(Set.of(), ControlHandler.readHashSet(snapshot.modelHashes()));
    }

    @Test
    void presentModelHashesRoundTrip() {
        var bytes = new byte[Hash256.SIZE];
        bytes[0] = 1;
        var hash = new Hash256(bytes);
        var snapshot = StarredModelSnapshots.create(Set.of(hash));

        assertEquals(Set.of(hash), ControlHandler.readHashSet(snapshot.modelHashes()));
    }

    @Test
    void duplicateModelHashesRejectTheWholeSnapshot() {
        var bytes = new byte[Hash256.SIZE];
        bytes[0] = 2;
        var snapshot = StarredModelsSnapshot.newBuilder()
                .addModelHashes(ByteBuffer.wrap(bytes))
                .addModelHashes(ByteBuffer.wrap(bytes.clone()))
                .build();

        assertNull(ControlHandler.readHashSet(snapshot.modelHashes()));
    }

    @Test
    void modelHashCountAboveLimitRejectsTheWholeSnapshot() {
        var values = new ArrayList<ByteBuffer>(StarredModelSnapshots.MAX_MODEL_SET_SIZE + 1);
        for (var i = 0; i <= StarredModelSnapshots.MAX_MODEL_SET_SIZE; i++) {
            var bytes = new byte[Hash256.SIZE];
            bytes[0] = (byte) (i >>> 24);
            bytes[1] = (byte) (i >>> 16);
            bytes[2] = (byte) (i >>> 8);
            bytes[3] = (byte) i;
            values.add(ByteBuffer.wrap(bytes));
        }

        assertNull(ControlHandler.readHashSet(values));
    }

    @Test
    void invalidModelHashRejectsTheWholeSnapshot() {
        var snapshot = StarredModelsSnapshot.newBuilder()
                .addModelHashes(ByteBuffer.wrap(new byte[Hash256.SIZE]))
                .addModelHashes(ByteBuffer.wrap(new byte[Hash256.SIZE - 1]))
                .build();

        assertNull(ControlHandler.readHashSet(snapshot.modelHashes()));
    }
}
