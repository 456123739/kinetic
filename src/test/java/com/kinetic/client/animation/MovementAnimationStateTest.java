package com.kinetic.client.animation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MovementAnimationStateTest {
    @Test
    void jumpStyleUsesMeasuredTakeoffSpeedBands() {
        assertEquals(MovementAnimationState.JumpStyle.GENERIC,
                MovementAnimationState.classifyJump(0.0));
        assertEquals(MovementAnimationState.JumpStyle.GENERIC,
                MovementAnimationState.classifyJump(0.0024));
        assertEquals(MovementAnimationState.JumpStyle.WALKING,
                MovementAnimationState.classifyJump(0.0025));
        assertEquals(MovementAnimationState.JumpStyle.WALKING,
                MovementAnimationState.classifyJump(0.0143));
        assertEquals(MovementAnimationState.JumpStyle.SPRINT,
                MovementAnimationState.classifyJump(0.0144));
    }

    @Test
    void takeoffClassificationStaysLatchedUntilLanding() {
        var latch = new MovementAnimationState.JumpLatch();
        assertEquals(MovementAnimationState.JumpStyle.GENERIC,
                latch.observe(true, false, 0.0));
        assertEquals(MovementAnimationState.JumpStyle.SPRINT,
                latch.observe(false, false, 0.02));
        assertEquals(MovementAnimationState.JumpStyle.SPRINT,
                latch.observe(false, false, 0.0001));
        assertEquals(MovementAnimationState.JumpStyle.GENERIC,
                latch.observe(true, false, 0.0001));
        assertEquals(MovementAnimationState.JumpStyle.WALKING,
                latch.observe(false, false, 0.006));
    }

    @Test
    void waterClearsJumpVariantAndDoesNotReclassifyMidair() {
        var latch = new MovementAnimationState.JumpLatch();
        latch.observe(true, false, 0.0);
        assertEquals(MovementAnimationState.JumpStyle.SPRINT,
                latch.observe(false, false, 0.02));
        assertEquals(MovementAnimationState.JumpStyle.GENERIC,
                latch.observe(false, true, 0.03));
        assertEquals(MovementAnimationState.JumpStyle.GENERIC,
                latch.observe(false, false, 0.03));
    }

    @Test
    void airtimeGatesTheJumpArcAndFallsBackToTheHoverState() {
        var state = new MovementAnimationState();
        state.updateSample(true, false, 0.006, 0);
        assertFalse(state.insideJumpArc(), "on the ground the arc is not active");
        for (int tick = 1; tick <= MovementAnimationState.JUMP_ARC_TICKS; tick++) {
            state.updateSample(false, false, 0.006, tick);
            assertTrue(state.insideJumpArc(), "tick " + tick + " still belongs to the one-shot arc");
            assertEquals(tick, state.airTicks());
        }
        state.updateSample(false, false, 0.006, MovementAnimationState.JUMP_ARC_TICKS + 1);
        assertFalse(state.insideJumpArc(), "past the arc the fall state owns the player");
        state.updateSample(true, false, 0.006, MovementAnimationState.JUMP_ARC_TICKS + 2);
        assertEquals(0, state.airTicks(), "touchdown resets the airtime");
        state.updateSample(false, true, 0.006, MovementAnimationState.JUMP_ARC_TICKS + 3);
        assertEquals(0, state.airTicks(), "water resets the airtime");
    }

    @Test
    void repeatedRenderSamplingWithinOneTickDoesNotAdvanceTheLatch() {
        var state = new MovementAnimationState();
        state.updateSample(true, false, 0.0, 10);
        state.updateSample(false, false, 0.02, 11);
        state.updateSample(false, false, 0.0001, 11);
        assertEquals(MovementAnimationState.JumpStyle.SPRINT, state.jumpStyle());
        state.updateSample(true, false, 0.0, 12);
        assertEquals(MovementAnimationState.JumpStyle.GENERIC, state.jumpStyle());
        state.reset();
        assertEquals(MovementAnimationState.JumpStyle.GENERIC, state.jumpStyle());
        assertFalse(state.isMeasuredSprinting());
    }

    @Test
    void sprintUsesEnterExitHysteresisAndDoesNotFlickerAtThreshold() {
        var sprinting = false;
        sprinting = MovementAnimationState.advanceSprint(sprinting, 0.0144);
        assertTrue(sprinting);
        sprinting = MovementAnimationState.advanceSprint(sprinting, 0.012);
        assertTrue(sprinting);
        sprinting = MovementAnimationState.advanceSprint(sprinting, 0.01);
        assertTrue(sprinting);
        sprinting = MovementAnimationState.advanceSprint(sprinting, 0.0099);
        assertFalse(sprinting);
        sprinting = MovementAnimationState.advanceSprint(sprinting, 0.012);
        assertFalse(sprinting);
        sprinting = MovementAnimationState.advanceSprint(sprinting, 0.0144);
        assertTrue(sprinting);
    }
}
