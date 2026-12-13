package com.kinetic.client.animation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 载具内"原地跑跳 / 悬空"回归：乘客的 {@code onGround()} 恒为 false，
 * 所以"载具活着"必须按接地处理，否则滞空计数永远清不掉。
 *
 * <p>实测事实（服务端自检）：骑上猪后 {@code onGround=false}，两 tick 后 {@code airTicks=2}，
 * 于是主控制器先播跳跃弧线、之后一直播 {@code fall}；载具一快还会被判成 {@code sprint_jump}。
 */
class MovementRidingTest {

    @Test
    void ridingNeverAccumulatesAirTicks() {
        MovementAnimationState state = new MovementAnimationState();
        state.updateFromPosition(true, false, false, 0.0, 0.0, 0);
        // 骑上去：onGround 变 false（原版就是这样），但载具活着 → 按接地。
        for (int tick = 1; tick <= 40; tick++) {
            state.updateFromPosition(false, false, true, 0.0, 0.0, tick);
            assertTrue(state.airTicks() == 0,
                    "骑乘第 " + tick + " tick 不得累计滞空（实际 " + state.airTicks() + "）");
            assertFalse(state.insideJumpArc(), "骑乘不得进入跳跃弧线");
        }
    }

    @Test
    void ridingAtSpeedIsNotSprinting() {
        MovementAnimationState state = new MovementAnimationState();
        state.updateFromPosition(true, false, true, 0.0, 0.0, 0);
        // 载具飞快：0.4 格/tick，远超疾跑阈值。
        state.updateFromPosition(false, false, true, 0.4, 0.0, 1);
        assertFalse(state.isMeasuredSprinting(), "载具在动不等于玩家在疾跑");
        // 下车后同一速度必须立刻判定回疾跑（载具逻辑不得污染地面逻辑）。
        state.updateFromPosition(true, false, false, 0.8, 0.0, 2);
        assertTrue(state.isMeasuredSprinting(), "下车后按真实位移恢复疾跑判定");
    }

    @Test
    void leavingVehicleRestoresAirborneRule() {
        MovementAnimationState state = new MovementAnimationState();
        state.updateFromPosition(true, false, true, 0.0, 0.0, 0);
        state.updateFromPosition(false, false, true, 0.0, 0.0, 1);
        assertTrue(state.airTicks() == 0);
        // 真的跳下来（没有载具、也没落地）：必须恢复计滞空。
        state.updateFromPosition(false, false, false, 0.0, 0.0, 2);
        assertTrue(state.airTicks() == 1, "没有载具时离地仍要计滞空");
        assertTrue(state.insideJumpArc(), "离地第一 tick 属于跳跃弧线");
    }

    @Test
    void ridingResetsJumpStyle() {
        MovementAnimationState state = new MovementAnimationState();
        // 先在地面加速起跳，拿到 SPRINT 风格。
        state.updateFromPosition(true, false, false, 0.0, 0.0, 0);
        state.updateFromPosition(false, false, false, 0.4, 0.0, 1);
        assertTrue(state.jumpStyle() == MovementAnimationState.JumpStyle.SPRINT);
        // 骑上载具后必须回到 GENERIC，否则载具里仍会播疾跑跳。
        state.updateFromPosition(false, false, true, 0.4, 0.0, 2);
        assertTrue(state.jumpStyle() == MovementAnimationState.JumpStyle.GENERIC,
                "骑乘必须清掉起跳风格（实际 " + state.jumpStyle() + "）");
    }
}
