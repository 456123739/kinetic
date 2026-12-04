package com.kinetic.hitbox;

/**
 * 站立模型坐标 ↔ 趴姿局部坐标。
 *
 * <p>趴姿 = 站立模型绕 X 放平（头朝 +Z）、身体抬到 y≈0.25、沿 Z 居中 ±0.9：
 * <pre>
 *   正向（站立 s → 趴姿 p）：p.x = s.x,  p.y = 0.25 - s.z,  p.z = s.y - 0.9
 *   逆向（趴姿 p → 站立 s）：s.x = p.x,  s.z = 0.25 - p.y,  s.y = p.z + 0.9
 * </pre>
 * 两者必须互为逆变换，误差 &lt; 1e-9。
 */
public final class ProneTransform {

    /** 身体沿 Z 的居中量（站立身高一半）。 */
    public static final double CENTER_Z = 0.9;
    /** 放平后身体厚度的一半，用来把模型抬到地面上方。 */
    public static final double LIFT_Y = 0.25;

    private ProneTransform() {
    }

    /** 站立模型坐标 → 趴姿局部坐标，写入 out[0..2]。 */
    public static void standingToProne(double sx, double sy, double sz, double[] out) {
        out[0] = sx;
        out[1] = LIFT_Y - sz;
        out[2] = sy - CENTER_Z;
    }

    /** 趴姿局部坐标 → 站立模型坐标，写入 out[0..2]。 */
    public static void proneToStanding(double px, double py, double pz, double[] out) {
        out[0] = px;
        out[1] = pz + CENTER_Z;
        out[2] = LIFT_Y - py;
    }
}
