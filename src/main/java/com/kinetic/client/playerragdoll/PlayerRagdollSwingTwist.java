package com.kinetic.client.playerragdoll;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Jolt {@code SixDOFConstraint} 的旋转限制测量：与 {@code SwingTwistConstraintPart} 同一套摆动-扭转分解。
 *
 * <p>约束空间里 X 轴是扭转轴（{@code RotationX}），Y/Z 轴是摆动角（Pyramid 时用
 * {@code atan2(swing.y, swing.w)} / {@code atan2(swing.z, swing.w)} 的 2 倍）。
 * 死亡瞬间的初始姿态可能落在预设限制之外：Jolt 会把它硬拉回限制内（第一帧就跳变）。
 * 这里照 Jolt 的算法算出「初始姿态在三个轴上的角度」，调用方据此把限制放宽到包含初值，
 * 保证首帧与死亡姿态一致。
 */
final class PlayerRagdollSwingTwist {
    private PlayerRagdollSwingTwist() {
    }

    /** 结果（弧度）：0 扭转、1 摆动 Y、2 摆动 Z。 */
    static void angles(Quaternionf q, float[] out) {
        float x = q.x;
        float y = q.y;
        float z = q.z;
        float w = q.w;
        float s = (float) Math.sqrt(w * w + x * x);
        float twistX;
        float twistW;
        float swingY;
        float swingZ;
        float swingW;
        if (s != 0f) {
            twistX = x / s;
            twistW = w / s;
            swingY = (w * y - x * z) / s;
            swingZ = (w * z + x * y) / s;
            swingW = s;
        } else {
            twistX = 0f;
            twistW = 1f;
            swingY = y;
            swingZ = z;
            swingW = w;
        }
        if (swingW < 0f) {
            swingW = -swingW;
            swingY = -swingY;
            swingZ = -swingZ;
        }
        if (twistW < 0f) {
            twistW = -twistW;
            twistX = -twistX;
        }
        out[0] = 2f * (float) Math.atan2(twistX, twistW);
        out[1] = 2f * (float) Math.atan2(swingY, swingW);
        out[2] = 2f * (float) Math.atan2(swingZ, swingW);
    }

    /** 约束坐标系（X/Y/Z 三轴 → 模型坐标）的四元数；三个轴必须是正交单位向量。 */
    static Quaternionf frame(PlayerRagdollRig.Joint joint, Quaternionf dest) {
        float xx = joint.axisXx(), xy = joint.axisXy(), xz = joint.axisXz();
        float yx = joint.axisYx(), yy = joint.axisYy(), yz = joint.axisYz();
        // Z = X × Y
        float zx = xy * yz - xz * yy;
        float zy = xz * yx - xx * yz;
        float zz = xx * yy - xy * yx;
        return dest.setFromNormalized(new org.joml.Matrix3f(xx, yx, zx, xy, yy, zy, xz, yz, zz));
    }

    /** 把 qRel（模型坐标系下的相对旋转）转到约束坐标系。 */
    static Quaternionf toConstraint(Quaternionf frame, Quaternionf relative, Quaternionf dest) {
        return dest.set(frame).conjugate().mul(relative).mul(frame);
    }

    /** 把初始角度把限制放宽到包含它。 */
    static float widenMin(float configured, float current) {
        return Math.min(configured, current);
    }

    static float widenMax(float configured, float current) {
        return Math.max(configured, current);
    }

    static Vector3f axis(float x, float y, float z) {
        return new Vector3f(x, y, z);
    }
}
