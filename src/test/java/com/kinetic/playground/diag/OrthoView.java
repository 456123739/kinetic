package com.kinetic.playground.diag;

/**
 * 正交相机：绕 Y 轴 yaw、再抬 elevation。诊断图统一用它，保证同一格里的两类几何可比。
 *
 * <p>为什么是正交而不是透视：诊断要比"两点是否重合"。透视会让远近不同的两个点投影到一起，
 * 看起来重合、实际相差很远——这正是要避免的视错觉。正交投影下，屏幕重合 ⇔ 沿视线方向共线。
 */
public final class OrthoView {

    private final double yaw;
    private final double elevation;

    public OrthoView(double yawDegrees, double elevationDegrees) {
        this.yaw = Math.toRadians(yawDegrees);
        this.elevation = Math.toRadians(elevationDegrees);
    }

    /** 投影到屏幕坐标：u 向右，v 向上（调用方自己翻转成屏幕 Y）。 */
    public double[] project(double x, double y, double z) {
        double rx = x * Math.cos(yaw) + z * Math.sin(yaw);
        double rz = -x * Math.sin(yaw) + z * Math.cos(yaw);
        double ry = y * Math.cos(elevation) - rz * Math.sin(elevation);
        return new double[]{rx, ry};
    }

    /** 深度（越大越远），用于画家算法排序。 */
    public double depth(double x, double y, double z) {
        double rz = -x * Math.sin(yaw) + z * Math.cos(yaw);
        return y * Math.sin(elevation) + rz * Math.cos(elevation);
    }
}
