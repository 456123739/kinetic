package com.kinetic.network.protocol;

import com.kinetic.model.domain.Hash256;
import com.kinetic.proto.network.ModelReference;
import com.kinetic.util.ProtoBytes;
import java.nio.ByteBuffer;
import org.jetbrains.annotations.Nullable;

public final class ModelReferenceCodec {
    private ModelReferenceCodec() {
    }

    public static ModelReference create(
            @Nullable Hash256 hash, @Nullable Hash256 builtinDefaultHash) {
        return create(hash, builtinDefaultHash, false);
    }

    public static ModelReference create(
            @Nullable Hash256 hash, @Nullable Hash256 builtinDefaultHash,
            boolean builtinSlim) {
        var builder = ModelReference.newBuilder();
        if (builtinSlim) {
            builder.setBuiltinSlim(true);
        } else if (hash == null || hash.equals(builtinDefaultHash)) {
            builder.setBuiltinDefault(true);
        } else {
            builder.setModelHash(ByteBuffer.wrap(hash.bytes()));
        }
        return builder.build();
    }

    /** Returns null for the intrinsic builtin default. */
    public static @Nullable Hash256 read(ModelReference value) {
        if (value == null) {
            throw new IllegalArgumentException("Missing model reference");
        }
        if (value.hasBuiltinDefault() && value.builtinDefault()
                || value.hasBuiltinSlim() && value.builtinSlim()) {
            return null;
        }
        if (!value.hasModelHash() || value.modelHash().remaining() != Hash256.SIZE) {
            throw new IllegalArgumentException("Invalid model reference");
        }
        return new Hash256(ProtoBytes.copy(value.modelHash()));
    }

    /** True for the slim builtin player flag; callers that need the local hash resolve it themselves. */
    public static boolean readBuiltinSlim(ModelReference value) {
        return value != null && value.hasBuiltinSlim() && value.builtinSlim();
    }

    public static boolean valid(ModelReference value) {
        return value != null && (value.hasBuiltinDefault() && value.builtinDefault()
                || value.hasBuiltinSlim() && value.builtinSlim()
                || value.hasModelHash() && value.modelHash().remaining() == Hash256.SIZE);
    }
}
