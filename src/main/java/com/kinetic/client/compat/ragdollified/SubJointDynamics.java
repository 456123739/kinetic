package com.kinetic.client.compat.ragdollified;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 细分子骨骼的积分核心：不依赖布娃娃提供方的任何类型，可在无模组环境下单测。
 *
 * <p><b>为什么单独抽出来</b>：这些数值曾经挂在 {@code KineticRagdollState} 里，而那个类在静态初始化时
 * 就引用 {@code RagdollPart}，在 JUnit 里根本加载不了——于是"关节会不会抖"这类问题只能靠实机肉眼看，
 * 出了问题也无从复现。抽出来之后，力矩与积分都能离线断言。
 */
final class SubJointDynamics {
    /**
     * 角速度上限（弧度/秒）。
     *
     * <p>提供方在接触求解、休眠切换时会有毫米级的瞬时修正；任何基于位置差分的力矩都会把它放大。
     * 这里除了不使用差分项，再给角速度封顶，保证再离谱的力矩也不会把子骨骼甩出去。
     */
    static final float MAX_ANGULAR_SPEED = 20f;

    private SubJointDynamics() {
    }

    /**
     * Frame-rate-independent first-order velocity low-pass. It keeps useful impact impulses while
     * suppressing the small high-frequency corrections that made the old second-difference input twitch.
     */
    static float filterAxis(float previous, float measured, float dt, float timeConstant) {
        float alpha = 1f - (float) Math.exp(-dt / timeConstant);
        return previous + (measured - previous) * alpha;
    }

    /** Inertial lag torque in the parent frame, using the current (rotated) limb direction. */
    static void inertiaTorque(Vector3f restDirection, Quaternionf jointRotation,
                              Vector3f parentAcceleration, float gain, Vector3f out) {
        out.set(restDirection).rotate(jointRotation).cross(parentAcceleration).mul(-gain);
    }

    /** A render frame with no fixed substep must never be the reason a captured joint freezes. */
    static boolean maySleepAfterSteps(int completedSteps, boolean physicallySettled) {
        return completedSteps > 0 && physicallySettled;
    }

    /**
     * Whether a cached sleeping pose must integrate again after the terrain under its torso changed.
     * Losing terrain information is not a change; gaining it must wake constraints that were never run.
     */
    static boolean terrainChanged(float previousGroundY, float currentGroundY) {
        if (Float.isNaN(currentGroundY)) {
            return false;
        }
        return Float.isNaN(previousGroundY)
                || Math.abs(currentGroundY - previousGroundY) > 0.02f;
    }

    /** 单轴角速度推进：{@code ω' = clamp(ω + τ·dt)}。 */
    static float stepAngularVelocity(float velocity, float torque, float dt) {
        float next = velocity + torque * dt;
        if (next > MAX_ANGULAR_SPEED) {
            return MAX_ANGULAR_SPEED;
        }
        if (next < -MAX_ANGULAR_SPEED) {
            return -MAX_ANGULAR_SPEED;
        }
        return next;
    }

    /**
     * 重力下垂力矩：{@code (jointRotation * rest) × gravityInParent × gain}。
     *
     * <p>力臂必须随当前关节角旋转。使用未旋转的 rest 会把直立父级下的任意弯姿错误地当成零力矩，
     * 或在翻滚父级下施加不随角度收敛的恒力矩。当前方向与重力平行时才是平衡点。
     */
    static void gravityTorque(Vector3f restDirection, Quaternionf jointRotation,
                              Vector3f gravityInParent, float gain, Vector3f out) {
        out.set(restDirection).rotate(jointRotation).cross(gravityInParent).mul(gain);
    }
}
