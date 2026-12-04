package com.kinetic.hitbox;

/**
 * 世界坐标 ↔ 命中骨架局部坐标。
 *
 * <p>复合顺序（正向：局部 → 世界）：
 * <pre>
 *   局部（站立模型坐标）
 *     → [若趴姿] standingToProne  （绕 X 放平 + 居中 + 抬升）
 *     → 绕 Y 旋转 (180 - yBodyRot)
 *     → 加上玩家脚底位置
 * </pre>
 * 逆向严格反序：先减位置 → 反 yaw → [若趴姿] proneToStanding。
 *
 * <p>抽出来的原因：这套复合此前写在 mixin 里无法单测，导致"卧姿扫不到"排查了三轮。
 * 现在可以用往返一致性直接验证。
 */
public final class HitFrameTransform {

    private HitFrameTransform() {
    }

    /** 局部（站立模型坐标）→ 世界。 */
    public static void toWorld(double px, double py, double pz, float bodyRot, boolean prone,
                               double x, double y, double z, double[] out) {
        double ly = y;
        double lz = z;
        if (prone) {
            double[] tmp = new double[3];
            ProneTransform.standingToProne(x, y, z, tmp);
            ly = tmp[1];
            lz = tmp[2];
        }
        double yaw = Math.toRadians(180.0 - bodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        out[0] = px + x * cos - lz * sin;
        out[1] = py + ly;
        out[2] = pz + x * sin + lz * cos;
    }

    /** 世界 → 局部（站立模型坐标）。 */
    public static void toLocal(double px, double py, double pz, float bodyRot, boolean prone,
                               double wx, double wy, double wz, double[] out) {
        double dx = wx - px;
        double dy = wy - py;
        double dz = wz - pz;
        double yaw = -Math.toRadians(180.0 - bodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        double yx = dx * cos - dz * sin;
        double yz = dx * sin + dz * cos;
        if (prone) {
            ProneTransform.proneToStanding(yx, dy, yz, out);
            return;
        }
        out[0] = yx;
        out[1] = dy;
        out[2] = yz;
    }
}
