package com.kinetic.natives.image;

import com.kinetic.buffer.NativeBuffer;

import java.io.IOException;
import java.lang.ref.Reference;

/** Native image encoder. Minecraft NativeImage access stays in client adapters. */
public final class ImageEncoder {
    private ImageEncoder() {
    }

    public static Image encodeLossy(NativeBuffer pixels, int width, int height,
                                    int maxWidth, int maxHeight) throws IOException {
        validatePixelBuffer(pixels.size(), width, height);
        return encode(pixels.ptr(), pixels, width, height, false, maxWidth, maxHeight);
    }

    public static Image encodeLossless(NativeBuffer pixels, int width, int height)
            throws IOException {
        validatePixelBuffer(pixels.size(), width, height);
        return encode(pixels.ptr(), pixels, width, height, true, 0, 0);
    }

    /** Client adapter entry point; owner keeps the client pixel allocation alive. */
    public static Image encodeLossy(long pixels, Object owner, int width, int height,
                                    int maxWidth, int maxHeight) throws IOException {
        validatePixelBuffer(requiredPixelBytes(width, height), width, height);
        return encode(pixels, owner, width, height, false, maxWidth, maxHeight);
    }

    /** Client adapter entry point; owner keeps the client pixel allocation alive. */
    public static Image encodeLossless(long pixels, Object owner, int width, int height)
            throws IOException {
        validatePixelBuffer(requiredPixelBytes(width, height), width, height);
        return encode(pixels, owner, width, height, true, 0, 0);
    }

    private static Image encode(long pixels, Object pixelsOwner, int width, int height,
                                boolean lossless, int maxWidth, int maxHeight) throws IOException {
        var capacity = Math.toIntExact(requiredPixelBytes(width, height));
        try (var dstScope = NativeBuffer.allocateWithScope(capacity)) {
            var dst = dstScope.get();
            final long result;
            try {
                result = nEncode(pixels, width, height, dst.ptr(), dst.size(),
                        lossless, maxWidth, maxHeight);
            } finally {
                Reference.reachabilityFence(pixelsOwner);
                Reference.reachabilityFence(dst);
            }
            if (result == 0) {
                throw new IOException("Failed to encode image");
            }
            var resultWidth = (int) ((result >>> 48) & 0xFFFFL);
            var resultHeight = (int) ((result >>> 32) & 0xFFFFL);
            var format = (int) ((result >>> 28) & 0xFL);
            var size = (int) (result & 0x0FFFFFFFL);
            if (format < 0 || format >= Image.Format.VALUES.size()
                    || size <= 0 || size > dst.size()) {
                throw new IOException("Native image encoder returned invalid metadata");
            }
            return new Image(Image.Format.VALUES.get(format), resultWidth, resultHeight,
                    dstScope.release().slice(0, size));
        }
    }

    private static void validatePixelBuffer(long size, int width, int height) {
        if (size < requiredPixelBytes(width, height)) {
            throw new IllegalArgumentException("Illegal pixels buffer size");
        }
    }

    private static long requiredPixelBytes(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid image dimensions");
        }
        return Math.multiplyExact(Math.multiplyExact((long) width, height), 4L);
    }

    private static native long nEncode(long pixels, int width, int height,
                                       long dst, long dst_size,
                                       boolean lossless, int maxWidth, int maxHeight);
}
