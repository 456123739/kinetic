package com.kinetic.network.protocol;

import com.kinetic.model.domain.Hash256;
import com.kinetic.proto.network.ModelReference;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelReferenceCodecTest {
    @Test
    void distinguishesIntrinsicDefaultFromRegularHash() {
        var hash = hash(1);
        var regular = ModelReferenceCodec.create(hash, null);
        assertEquals(hash, ModelReferenceCodec.read(regular));

        var builtin = ModelReferenceCodec.create(null, hash);
        assertNull(ModelReferenceCodec.read(builtin));
        assertTrue(ModelReferenceCodec.valid(builtin));
    }

    @Test
    void slimFlagIsCompactAndDistinctFromHashes() {
        var slim = ModelReferenceCodec.create(hash(3), hash(4), true);
        assertTrue(ModelReferenceCodec.readBuiltinSlim(slim));
        assertNull(ModelReferenceCodec.read(slim));
        assertTrue(ModelReferenceCodec.valid(slim));
        assertEquals(2, slim.getSerializedSize());

        var regular = ModelReferenceCodec.create(hash(3), hash(4));
        assertFalse(ModelReferenceCodec.readBuiltinSlim(regular));
        assertEquals(hash(3), ModelReferenceCodec.read(regular));
    }

    @Test
    void rejectsAbsentFalseAndTruncatedReferences() {
        assertThrows(IllegalArgumentException.class, () -> ModelReferenceCodec.read(null));
        assertFalse(ModelReferenceCodec.valid(ModelReference.newBuilder().build()));
        assertFalse(ModelReferenceCodec.valid(ModelReference.newBuilder()
                .setBuiltinDefault(false).build()));
        assertFalse(ModelReferenceCodec.valid(ModelReference.newBuilder()
                .setBuiltinSlim(false).build()));
        assertThrows(IllegalArgumentException.class, () -> ModelReferenceCodec.read(
                ModelReference.newBuilder().setBuiltinSlim(false).build()));
        assertFalse(ModelReferenceCodec.valid(ModelReference.newBuilder()
                .setModelHash(ByteBuffer.wrap(new byte[Hash256.SIZE - 1])).build()));
    }

    private static Hash256 hash(int marker) {
        var bytes = new byte[Hash256.SIZE];
        bytes[bytes.length - 1] = (byte) marker;
        return new Hash256(bytes);
    }
}
