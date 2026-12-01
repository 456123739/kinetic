package com.kinetic.client.animation;

import net.minecraft.world.entity.player.Player;

/** Per-entity movement facts sampled by {@code PlayerStateTracker}. */
public final class MovementAnimationState {
    /** Read-only fallback for non-player preview entities that never run player sampling. */
    public static final MovementAnimationState FALLBACK = new MovementAnimationState();

    /** Walking motion above this horizontal speed squared gets its own jump. */
    public static final double WALKING_JUMP_MIN_SPEED_SQR = 0.0025;
    /** Enter measured sprint at 0.12 blocks/tick horizontal speed. */
    public static final double SPRINT_ENTER_SPEED_SQR = 0.0144;
    /** Leave measured sprint below 0.10 blocks/tick horizontal speed. */
    public static final double SPRINT_EXIT_SPEED_SQR = 0.01;

    /**
     * Airborne ticks covered by the one-shot jump arc.
     *
     * <p>The jump clips are {@code PLAY_ONCE} and last 0.60 s (12 ticks). After this many
     * airborne ticks the state switches to the looping {@code fall} clip, which starts from the
     * same pose the jump arc ends on, so long falls never replay the jump and the hand-over is
     * pose-continuous.
     */
    public static final int JUMP_ARC_TICKS = 11;

    private final JumpLatch jumpLatch = new JumpLatch();
    private int lastSampleTick = Integer.MIN_VALUE;
    private int airTicks;
    private boolean sprinting;
    private JumpStyle jumpStyle = JumpStyle.GENERIC;

    public synchronized void update(Player player) {
        updateSample(player.onGround(), player.isInWater(),
                player.getDeltaMovement().horizontalDistanceSqr(), player.tickCount);
    }

    /** Package-private seam for deterministic lifecycle tests and non-Minecraft sampling hosts. */
    synchronized void updateSample(boolean onGround, boolean inWater,
                                   double horizontalSpeedSqr, int tick) {
        if (lastSampleTick == tick) {
            return;
        }
        jumpStyle = jumpLatch.observe(onGround, inWater, horizontalSpeedSqr);
        airTicks = onGround || inWater ? 0 : airTicks + 1;
        sprinting = onGround && !inWater && advanceSprint(sprinting, horizontalSpeedSqr);
        lastSampleTick = tick;
    }

    public synchronized JumpStyle jumpStyle() {
        return jumpStyle;
    }

    /** Continuous airborne ticks; 0 on the ground and in water. */
    public synchronized int airTicks() {
        return airTicks;
    }

    /** True while the one-shot jump arc owns the airborne state. */
    public synchronized boolean insideJumpArc() {
        return airTicks > 0 && airTicks <= JUMP_ARC_TICKS;
    }

    public synchronized boolean isMeasuredSprinting() {
        return sprinting;
    }

    public synchronized void reset() {
        jumpLatch.reset();
        lastSampleTick = Integer.MIN_VALUE;
        airTicks = 0;
        sprinting = false;
        jumpStyle = JumpStyle.GENERIC;
    }

    static JumpStyle classifyJump(double horizontalSpeedSqr) {
        if (horizontalSpeedSqr >= SPRINT_ENTER_SPEED_SQR) {
            return JumpStyle.SPRINT;
        }
        if (horizontalSpeedSqr >= WALKING_JUMP_MIN_SPEED_SQR) {
            return JumpStyle.WALKING;
        }
        return JumpStyle.GENERIC;
    }

    static boolean advanceSprint(boolean currentlySprinting, double horizontalSpeedSqr) {
        return currentlySprinting
                ? horizontalSpeedSqr >= SPRINT_EXIT_SPEED_SQR
                : horizontalSpeedSqr >= SPRINT_ENTER_SPEED_SQR;
    }

    public enum JumpStyle {
        GENERIC,
        WALKING,
        SPRINT
    }

    /** Latches takeoff speed until landing, independently of airborne deceleration. */
    static final class JumpLatch {
        private boolean initialized;
        private boolean lastOnGround;
        private JumpStyle style = JumpStyle.GENERIC;

        JumpStyle observe(boolean onGround, boolean inWater, double horizontalSpeedSqr) {
            if (!initialized) {
                initialized = true;
                lastOnGround = onGround;
                if (!onGround && !inWater) {
                    style = classifyJump(horizontalSpeedSqr);
                }
                return style;
            }

            if (onGround || inWater) {
                style = JumpStyle.GENERIC;
            } else if (lastOnGround) {
                style = classifyJump(horizontalSpeedSqr);
            }
            lastOnGround = onGround;
            return style;
        }

        void reset() {
            initialized = false;
            lastOnGround = false;
            style = JumpStyle.GENERIC;
        }
    }
}
