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

    public double yawRadians() {
        return yaw;
    }

    public double elevationRadians() {
        return elevation;
    }

    /**
     * 观察方向（从物体指向观察者），正交相机下与位置无关，可直接用于背面剔除。
     *
     * <p>推导：投影的零空间即视线方向。由 u=0、v=0 解得 (sin yaw, −tan elev, −cos yaw)，
     * 归一化后取反即为指向观察者的方向。
     */
    public double[] toViewer() {
        double x = Math.sin(yaw);
        double y = -Math.tan(elevation);
        double z = -Math.cos(yaw);
        double len = Math.sqrt(x * x + y * y + z * z);
        return new double[]{-x / len, -y / len, -z / len};
    }

    /** 深度：**越大越靠近观察者**（等于点到 toViewer 方向的投影）。排序必须按它升序。 */
    public double depth(double x, double y, double z) {
        double rz = -x * Math.sin(yaw) + z * Math.cos(yaw);
        return y * Math.sin(elevation) + rz * Math.cos(elevation);
    }
}
