package com.kinetic.network.forge;

import com.kinetic.buffer.ArrayBuffer;
import com.kinetic.buffer.UniBuffer;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;

import java.lang.ref.Reference;

public final class ForgeUniBufferIO {
    private ForgeUniBufferIO() {
    }

    public static void write(FriendlyByteBuf target, UniBuffer source) {
        try (var array = source.acquireArray()) {
            target.writeBytes(array.array(), array.arrayOffset(), array.size());
        } finally {
            Reference.reachabilityFence(source);
            Reference.reachabilityFence(target);
        }
    }

    /** Copies an inbound Forge buffer into ordinary heap storage. */
    public static ArrayBuffer readArray(FriendlyByteBuf source, int length) {
        if (length < 0 || length > source.readableBytes()) {
            throw new IndexOutOfBoundsException();
        }
        var target = ArrayBuffer.allocate(length);
        try {
            source.getBytes(source.readerIndex(), target.array(), target.arrayOffset(), length);
            source.skipBytes(length);
            return target;
        } catch (Throwable error) {
            target.close();
            throw error;
        } finally {
            Reference.reachabilityFence(source);
            Reference.reachabilityFence(target);
        }
    }

    static void copyFromNetty(ByteBuf source, int sourceIndex,
                              ArrayBuffer target, int targetOffset, int length) {
        if (sourceIndex < 0 || targetOffset < 0 || length < 0
                || sourceIndex > source.writerIndex() - length
                || targetOffset > target.size() - length) {
            throw new IndexOutOfBoundsException();
        }
        source.getBytes(sourceIndex, target.array(), target.arrayOffset() + targetOffset, length);
        Reference.reachabilityFence(source);
        Reference.reachabilityFence(target);
    }
}
