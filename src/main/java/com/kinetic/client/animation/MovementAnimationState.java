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
    private double lastX;
    private double lastZ;
    private boolean hasLastPosition;
    private int airTicks;
    private boolean sprinting;
    private JumpStyle jumpStyle = JumpStyle.GENERIC;

    /**
     * 用**实际位移**而不是 {@code getDeltaMovement()} 判定"在跑"。
     *
     * <p>远端玩家（别人看到的你）的 {@code getDeltaMovement()} 不是位移：客户端只在收到
     * 位移动画包时才会改它，玩家停下后不再发包，它要么是 0、要么停在旧值上按 0.98 慢慢衰减。
     * 实测后果就是"人已经站住了，别人还看到在原地跑"。而 x/z 的逐 tick 差量对本地和远端
     * 都是同一份真实位移，和 {@code walkAnimation} 用的是同一个量。
     */
    public synchronized void update(Player player) {
        updateFromPosition(player.onGround(), player.isInWater(), isRiding(player),
                player.getX(), player.getZ(), player.tickCount);
    }

    /**
     * 是否算"被载具托着"。
     *
     * <p>乘客的 {@code onGround()} 不是权威值：骑上载具那一刻位置被抬高，之后腿部逻辑不再跑，
     * 这个标记就一直停在 {@code false}。于是坐着不动的玩家会被判成"滞空"——第 1~11 tick 播跳跃弧线、
     * 之后一直播 fall，加速时还是 {@code sprint_jump}，正是"在载具里看自己在原地跑跳 / 悬空"。
     * 载具活着就说明玩家"踩"在它上面，按接地处理。
     */
    public static boolean isRiding(Player player) {
        var vehicle = player.getVehicle();
        return vehicle != null && vehicle.isAlive();
    }

    /** 包内可见的确定性接缝：只吃数字，便于单测。 */
    synchronized void updateFromPosition(boolean onGround, boolean inWater,
                                         double x, double z, int tick) {
        updateFromPosition(onGround, inWater, false, x, z, tick);
    }

    synchronized void updateFromPosition(boolean onGround, boolean inWater, boolean riding,
                                         double x, double z, int tick) {
        if (lastSampleTick == tick) {
            return;
        }
        // 被载具托着 = 接地：否则乘客永远清不掉滞空计数（见 isRiding 的说明）。
        boolean grounded = onGround || riding;
        double speedSqr = 0.0;
        if (hasLastPosition) {
            double dx = x - lastX;
            double dz = z - lastZ;
            speedSqr = dx * dx + dz * dz;
        }
        lastX = x;
        lastZ = z;
        hasLastPosition = true;
        updateSample(grounded, inWater, speedSqr, tick, riding);
    }

    /** Package-private seam for deterministic lifecycle tests and non-Minecraft sampling hosts. */
    synchronized void updateSample(boolean onGround, boolean inWater,
                                   double horizontalSpeedSqr, int tick) {
        updateSample(onGround, inWater, horizontalSpeedSqr, tick, false);
    }

    synchronized void updateSample(boolean onGround, boolean inWater,
                                   double horizontalSpeedSqr, int tick, boolean riding) {
        if (lastSampleTick == tick) {
            return;
        }
        jumpStyle = jumpLatch.observe(onGround, inWater, horizontalSpeedSqr);
        airTicks = onGround || inWater || riding ? 0 : airTicks + 1;
        // 骑乘时玩家的"冲刺"是载具在动，不是他在跑；交给载具动画。
        sprinting = onGround && !inWater && !riding
                && advanceSprint(sprinting, horizontalSpeedSqr);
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
        lastX = 0.0;
        lastZ = 0.0;
        hasLastPosition = false;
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
