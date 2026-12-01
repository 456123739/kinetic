package com.kinetic.capability;

/**
 * Tracks the movement axes in the same Q7 representation used on the wire.
 *
 * <p>Comparing the source floats is not equivalent to comparing the protocol values: Minecraft
 * can update {@code xxa/yya/zza} by a tiny amount while the signed Q7 value remains unchanged.
 * Keeping the comparison at the wire representation prevents those no-op changes from creating
 * player-state deltas without changing the protocol or its interpolation semantics.
 */
final class QuantizedMovementState {
    // Match the old tracker defaults: a newly attached player starts with zero movement axes.
    private int x;
    private int y;
    private int z;

    Changes observe(float xxa, float yya, float zza) {
        var nextX = quantize(xxa);
        var nextY = quantize(yya);
        var nextZ = quantize(zza);
        var changed = new Changes(nextX, nextY, nextZ,
                changed(x, nextX), changed(y, nextY), changed(z, nextZ));
        x = nextX;
        y = nextY;
        z = nextZ;
        return changed;
    }

    private static boolean changed(int previous, int next) {
        return previous != next;
    }

    static int quantize(float value) {
        var clamped = Math.max(-1F, Math.min(1F, value));
        return Math.round(clamped * 127F);
    }

    record Changes(int x, int y, int z,
                   boolean xChanged, boolean yChanged, boolean zChanged) {
        public boolean anyChanged() {
            return xChanged || yChanged || zChanged;
        }
    }
}
