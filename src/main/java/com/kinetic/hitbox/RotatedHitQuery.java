package com.kinetic.hitbox;

/**
 * 把"整副身体绕髋部旋转"折进射线：不重建形状，只把射线搬进身体坐标系。
 *
 * <p>为什么这样做：基形是常量，姿态只改变整体朝向。与其逐盒旋转（每盒一次矩阵乘，还要处理
 * 盒自身的旋转基），不如把射线的起点与方向逆变换一次，然后拿基形原样求交——两者数学上等价，
 * 但后者与盒数无关。
 *
 * <p>旋转复合顺序是 {@code R = Rx(θx)·Ry(θy)}，与资源里「{@code Root} 俯仰、{@code MAllBody}
 * 侧滚」的父子层级一致。顺序写反会让侧躺姿态偏掉一组角度，而且只在同时有俯仰与侧滚时才显形，
 * 是最难靠肉眼发现的那类错误。
 *
 * <p>角度按**模型 JSON 的原始度数**传入；X/Y 的符号换算由这里统一处理，与
 * {@link HitRigBuilder#rotate} 一致。
 */
public final class RotatedHitQuery {

    private final HitRig rig;
    private final double pivotX;
    private final double pivotY;
    private final double pivotZ;
    /** Rᵀ 的九个分量，列主序：把世界向量左乘它即得到身体坐标系里的向量。 */
    private final double[] inverse = new double[9];

    /**
     * @param rig    基形（坐标系已固定在模型空间，原点在脚底）
     * @param pivotY 旋转枢轴的高度（格），内置模型取髋部
     */
    public RotatedHitQuery(HitRig rig, double pivotY) {
        this(rig, 0, pivotY, 0);
    }

    public RotatedHitQuery(HitRig rig, double pivotX, double pivotY, double pivotZ) {
        this.rig = rig;
        this.pivotX = pivotX;
        this.pivotY = pivotY;
        this.pivotZ = pivotZ;
        setAngles(0, 0);
    }

    /** 设置整体朝向：{@code pitch} 为俯仰、{@code roll} 为侧滚，单位是模型 JSON 的度数。 */
    public void setAngles(double pitch, double roll) {
        // 与渲染侧同一套符号：rx/ry 取反，rz 不动。
        double ax = -Math.toRadians(pitch);
        double ay = -Math.toRadians(roll);
        double cx = Math.cos(ax);
        double sx = Math.sin(ax);
        double cy = Math.cos(ay);
        double sy = Math.sin(ay);
        // R = Rx·Ry；存 Rᵀ（转置即逆）按列主序展开。
        // Rx = [1 0 0; 0 cx -sx; 0 sx cx]，Ry = [cy 0 sy; 0 1 0; -sy 0 cy]
        double r00 = cy;
        double r01 = 0;
        double r02 = sy;
        double r10 = sx * sy;
        double r11 = cx;
        double r12 = -sx * cy;
        double r20 = -cx * sy;
        double r21 = sx;
        double r22 = cx * cy;
        // 转置
        inverse[0] = r00;
        inverse[1] = r10;
        inverse[2] = r20;
        inverse[3] = r01;
        inverse[4] = r11;
        inverse[5] = r21;
        inverse[6] = r02;
        inverse[7] = r12;
        inverse[8] = r22;
    }

    /** 线段求交：返回是否命中；命中量在 {@link #hitT()} / {@link #hitPart()}。 */
    public boolean querySegment(double ox, double oy, double oz,
                                double ex, double ey, double ez) {
        double[] a = toBody(ox, oy, oz);
        double[] b = toBody(ex, ey, ez);
        return rig.raycastSegment(a[0], a[1], a[2], b[0], b[1], b[2]);
    }

    /** 射线求交，方向必须已归一化。 */
    public boolean queryRay(double ox, double oy, double oz,
                            double dx, double dy, double dz, double maxT) {
        double[] origin = toBody(ox, oy, oz);
        double lx = inverse[0] * dx + inverse[1] * dy + inverse[2] * dz;
        double ly = inverse[3] * dx + inverse[4] * dy + inverse[5] * dz;
        double lz = inverse[6] * dx + inverse[7] * dy + inverse[8] * dz;
        return rig.raycast(origin[0], origin[1], origin[2], lx, ly, lz, maxT);
    }

    public double hitT() {
        return rig.hitT();
    }

    public HitPart hitPart() {
        return rig.hitPart();
    }

    public int hitBox() {
        return rig.hitBox();
    }

    /** 把世界坐标搬进身体坐标系：先减枢轴，再乘 Rᵀ，最后把枢轴加回去。 */
    private double[] toBody(double x, double y, double z) {
        double px = x - pivotX;
        double py = y - pivotY;
        double pz = z - pivotZ;
        return new double[]{
                inverse[0] * px + inverse[1] * py + inverse[2] * pz + pivotX,
                inverse[3] * px + inverse[4] * py + inverse[5] * pz + pivotY,
                inverse[6] * px + inverse[7] * py + inverse[8] * pz + pivotZ};
    }
}
