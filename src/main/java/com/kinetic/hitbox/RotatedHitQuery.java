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
 * <p><b>两个枢轴，不是一个。</b>资源里 {@code Root} 的枢轴在脚底 {@code (0,0,0)}，
 * {@code MAllBody} 的枢轴在髋部 {@code (0,12,0)}。所以整副身体的变换是
 * {@code p' = Rx( p_root )} 作用在「{@code Ry} 绕髋部转过的点」上：
 * <pre>p' = Rx( Ry(p − hip) + hip )</pre>
 * 把两个角都绕髋部转，在 {@code θx=90°} 时会偏出约 {@code 1.06} 格——侧躺时整个人错位。
 * 早先的实现正是这么写的，而交叉校验的参考实现把两根骨骼的枢轴都放在了髋部，
 * 等于把错误假设同时写进了被测与被参考两侧。
 *
 * <p>角度按**模型 JSON 的原始度数**传入；X/Y 的符号换算由这里统一处理，与
 * {@link HitRigBuilder#rotate} 一致。
 */
public final class RotatedHitQuery {

    private final HitRig rig;
    /** 侧滚枢轴：髋部。俯仰枢轴按资源固定在脚底原点。 */
    private final double pivotX;
    private final double pivotY;
    private final double pivotZ;
    /** Rxᵀ 的九个分量，列主序。 */
    private final double[] inversePitch = new double[9];
    /** Ryᵀ 的九个分量，列主序。 */
    private final double[] inverseRoll = new double[9];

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

    /** 设置整体朝向：{@code pitch} 为俯仰（绕脚底）、{@code roll} 为侧滚（绕髋部），单位是模型 JSON 的度数。 */
    public void setAngles(double pitch, double roll) {
        // 与渲染侧同一套符号：rx/ry 取反，rz 不动。
        double ax = -Math.toRadians(pitch);
        double ay = -Math.toRadians(roll);
        double cx = Math.cos(ax);
        double sx = Math.sin(ax);
        double cy = Math.cos(ay);
        double sy = Math.sin(ay);
        // Rxᵀ = [1 0 0; 0 cx sx; 0 -sx cx]
        inversePitch[0] = 1;
        inversePitch[1] = 0;
        inversePitch[2] = 0;
        inversePitch[3] = 0;
        inversePitch[4] = cx;
        inversePitch[5] = sx;
        inversePitch[6] = 0;
        inversePitch[7] = -sx;
        inversePitch[8] = cx;
        // Ryᵀ = [cy 0 -sy; 0 1 0; sy 0 cy]
        inverseRoll[0] = cy;
        inverseRoll[1] = 0;
        inverseRoll[2] = -sy;
        inverseRoll[3] = 0;
        inverseRoll[4] = 1;
        inverseRoll[5] = 0;
        inverseRoll[6] = sy;
        inverseRoll[7] = 0;
        inverseRoll[8] = cy;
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
        // 方向只转两次，不涉及枢轴平移。
        double[] u = apply(inversePitch, dx, dy, dz);
        double[] l = apply(inverseRoll, u[0], u[1], u[2]);
        return rig.raycast(origin[0], origin[1], origin[2], l[0], l[1], l[2], maxT);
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

    /**
     * 把世界坐标搬进身体坐标系，逐步反演 {@code p' = Rx( Ry(p − hip) + hip )}：
     * 先反俯仰（绕脚底原点），再反侧滚（绕髋部）。
     */
    private double[] toBody(double x, double y, double z) {
        double[] a = apply(inversePitch, x, y, z);
        double rx = a[0] - pivotX;
        double ry = a[1] - pivotY;
        double rz = a[2] - pivotZ;
        double[] b = apply(inverseRoll, rx, ry, rz);
        return new double[]{b[0] + pivotX, b[1] + pivotY, b[2] + pivotZ};
    }

    /** 左乘一个 3×3 矩阵：m 按行展开，{@code apply} 用的是行主序（注释曾误写为列主序）。 */
    private static double[] apply(double[] m, double x, double y, double z) {
        return new double[]{
                m[0] * x + m[1] * y + m[2] * z,
                m[3] * x + m[4] * y + m[5] * z,
                m[6] * x + m[7] * y + m[8] * z};
    }
}
