package com.kinetic.capability;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuantizedMovementStateTest {
    @Test
    void suppressesRawFloatChangesInsideTheSameWireBucket() {
        var state = new QuantizedMovementState();

        var first = state.observe(0.10F, 0F, -0.10F);
        var sameBucket = state.observe(0.101F, 0.001F, -0.101F);

        assertTrue(first.anyChanged(), "the first observation establishes all wire values");
        assertFalse(sameBucket.xChanged());
        assertFalse(sameBucket.yChanged());
        assertFalse(sameBucket.zChanged());
        assertEquals(first.x(), sameBucket.x());
        assertEquals(first.y(), sameBucket.y());
        assertEquals(first.z(), sameBucket.z());
    }

    @Test
    void reportsOnlyAxesThatCrossAQuantizedBoundary() {
        var state = new QuantizedMovementState();
        state.observe(0F, 0F, 0F);

        var changed = state.observe(1F / 127F, 0F, -1F / 127F);

        assertTrue(changed.xChanged());
        assertFalse(changed.yChanged());
        assertTrue(changed.zChanged());
        assertEquals(1, changed.x());
        assertEquals(0, changed.y());
        assertEquals(-1, changed.z());
    }

    @Test
    void clampsValuesToTheProtocolRange() {
        assertEquals(-127, QuantizedMovementState.quantize(-4F));
        assertEquals(127, QuantizedMovementState.quantize(4F));
        assertEquals(0, QuantizedMovementState.quantize(0F));
    }
}
