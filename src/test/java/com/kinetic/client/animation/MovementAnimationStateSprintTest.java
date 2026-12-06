package com.kinetic.client.animation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "原地跑步"回归：远端玩家的速度必须来自真实位移，不能来自 {@code getDeltaMovement()}。
 *
 * <p>这些用例只喂数字（x/z 每 tick 的变化），因此不依赖客户端，也不会因为 MC 版本变化而失真。
 */
class MovementAnimationStateSprintTest {

    @Test
    void stoppedPositionClearsSprintInOneTick() {
        MovementAnimationState state = new MovementAnimationState();
        state.updateFromPosition(true, false, 0.0, 0.0, 0);
        assertFalse(state.isMeasuredSprinting(), "初始不应是疾跑");

        state.updateFromPosition(true, false, 0.28, 0.0, 1);
        assertTrue(state.isMeasuredSprinting(), "0.28 格/tick 必须判定为疾跑");

        // 松开前进键：位置不再变化。以前这里读的是 getDeltaMovement()，
        // 而它不会随停下归零（旧值按 0.98 缓慢衰减），于是远端一直播跑步动画。
        state.updateFromPosition(true, false, 0.28, 0.0, 2);
        assertFalse(state.isMeasuredSprinting(), "站住当 tick 必须退出疾跑");
    }

    @Test
    void walkingSpeedNeverEntersSprint() {
        MovementAnimationState state = new MovementAnimationState();
        double x = 0.0;
        for (int tick = 0; tick < 40; tick++) {
            state.updateFromPosition(true, false, x, 0.0, tick);
            assertFalse(state.isMeasuredSprinting(), "0.1 格/tick 是走路，不是疾跑（tick " + tick + "）");
            x += 0.1;
        }
    }

    @Test
    void sameTickSampleIsIgnored() {
        MovementAnimationState state = new MovementAnimationState();
        state.updateFromPosition(true, false, 0.0, 0.0, 0);
        state.updateFromPosition(true, false, 0.28, 0.0, 1);
        assertTrue(state.isMeasuredSprinting());

        // 同一 tick 内重复采样（渲染帧比 tick 密）不得把位移算两遍。
        state.updateFromPosition(true, false, 0.28, 0.0, 1);
        assertTrue(state.isMeasuredSprinting());
        state.updateFromPosition(true, false, 0.28, 0.0, 2);
        assertFalse(state.isMeasuredSprinting());
    }

    @Test
    void airbornePlayerIsNotSprinting() {
        MovementAnimationState state = new MovementAnimationState();
        state.updateFromPosition(true, false, 0.0, 0.0, 0);
        state.updateFromPosition(true, false, 0.28, 0.0, 1);
        assertTrue(state.isMeasuredSprinting());

        state.updateFromPosition(false, false, 0.56, 0.0, 2);
        assertFalse(state.isMeasuredSprinting(), "离地即退出疾跑（与旧语义一致）");
    }

    @Test
    void resetClearsPositionHistory() {
        MovementAnimationState state = new MovementAnimationState();
        state.updateFromPosition(true, false, 0.0, 0.0, 0);
        state.updateFromPosition(true, false, 0.28, 0.0, 1);
        assertTrue(state.isMeasuredSprinting());

        state.reset();
        assertFalse(state.isMeasuredSprinting());
        // reset 之后第一帧没有参考点，按 0 速度处理，不得因为旧坐标产生一次假疾跑。
        state.updateFromPosition(true, false, 100.0, 100.0, 2);
        assertFalse(state.isMeasuredSprinting());
    }
}
