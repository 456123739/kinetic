package com.kinetic.hitbox;

/**
 * 某一时刻的命中形状：一组已按骨骼姿态变换好的盒，坐标在**实体局部空间**。
 *
 * <p>原点在脚底，Y 向上，-Z 为正面朝向（与模型静止空间一致；运行时整体按身体朝向旋转一次）。
 * 单位是格，与 Minecraft 的 {@code Vec3} 及射线同一尺度。
 *
 * <p>这个类刻意不分配内存：{@link HitRigBuilder#build()} 复用同一份数组重写所有盒，
 * 查询只写回三个标量字段。命中检测因此可以按"纯算术"估算开销，不会给服务端 GC 添压力。
 */
public final class HitRig {

    /** 每个盒在数组里的跨度：中心 3 + 旋转 9 + 半长 3。 */
    public static final int STRIDE = 15;

    private final double[] data;
    private final double[] boxBounds;
    private final byte[] parts;
    private final RigTemplate template;
    private final double[] bounds = new double[6];

    /** 当前查询的膨胀量（原版 AABB.inflate 的等价物）。0 表示精确形状。 */
    private double inflate;
    private double hitT;
    private double hitFraction;
    private int hitBox;
    private HitPart hitPart;
    /**
     * 是否已经成功重建过。
     *
     * <p>没有这个标记，首次 {@code rebuild()} 之前的数组全是零，位于原点的盒会被当成有效形状，
     * 任何穿过原点的射线都判命中并归到 {@link HitPart#HEAD}（枚举序数 0）——一份凭空出现的爆头。
     */
    private boolean built;

    HitRig(RigTemplate template) {
        this.template = template;
        int boxCount = template.boxCount();
        this.data = new double[boxCount * STRIDE];
        this.boxBounds = new double[boxCount * 6];
        this.parts = new byte[boxCount];
    }

    /** 命中盒所属的骨骼名，诊断与测试用。 */
    public String boxBoneName(int index) {
        return template.bones()[template.boxes()[index].bone()].name();
    }

    public int boxCount() {
        return parts.length;
    }

    double[] data() {
        return data;
    }

    byte[] parts() {
        return parts;
    }

    /** 由构建器在整组盒写完后调用；在此之前任何查询都必须判未命中。 */
    void markBuilt() {
        built = true;
    }

    /** 作废当前形状：重建开始时先调用，重建失败（非有限值等）就不再发布。 */
    void invalidate() {
        built = false;
        clearHit();
    }

    /** 是否已经有一副可用于求交的形状。 */
    public boolean isBuilt() {
        return built;
    }

    void setBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        bounds[0] = minX;
        bounds[1] = minY;
        bounds[2] = minZ;
        bounds[3] = maxX;
        bounds[4] = maxY;
        bounds[5] = maxZ;
    }

    void setBoxBounds(int index, double minX, double minY, double minZ,
                      double maxX, double maxY, double maxZ) {
        int offset = index * 6;
        boxBounds[offset] = minX;
        boxBounds[offset + 1] = minY;
        boxBounds[offset + 2] = minZ;
        boxBounds[offset + 3] = maxX;
        boxBounds[offset + 4] = maxY;
        boxBounds[offset + 5] = maxZ;
    }

    public double minX() {
        return bounds[0];
    }

    public double minY() {
        return bounds[1];
    }

    public double minZ() {
        return bounds[2];
    }

    public double maxX() {
        return bounds[3];
    }

    public double maxY() {
        return bounds[4];
    }

    public double maxZ() {
        return bounds[5];
    }

    /**
     * 最近一次求交的命中距离；**没有命中时是 {@link Double#NaN}**。
     *
     * @see #hitPart()
     */
    public double hitT() {
        return hitT;
    }

    /** 最近一次线段命中沿起点到终点的比例，范围为 (0, 1)。 */
    public double hitFraction() {
        return hitFraction;
    }

    /** 最近一次命中的分区；没有命中时是 {@code null}。 */
    public HitPart hitPart() {
        return hitPart;
    }

    /** 最近一次命中的盒下标；没有命中时是 {@code -1}。 */
    public int hitBox() {
        return hitBox;
    }

    /** 某个盒的中心（格，实体局部空间），供诊断与校验使用。 */
    public double boxCenterX(int index) {
        return data[index * STRIDE];
    }

    public double boxCenterY(int index) {
        return data[index * STRIDE + 1];
    }

    public double boxCenterZ(int index) {
        return data[index * STRIDE + 2];
    }

    /** 某个盒在该轴上的半长（格，实体局部空间）。 */
    public double boxHalfX(int index) {
        return boxHalf(index, 0);
    }

    public double boxHalfY(int index) {
        return boxHalf(index, 1);
    }

    public double boxHalfZ(int index) {
        return boxHalf(index, 2);
    }

    private double boxHalf(int index, int axis) {
        // 世界轴上的半投影 = |R 的第 axis 行| · h；矩阵按行存放，行起点是 3 + 3*axis。
        int b = index * STRIDE;
        int row = b + 3 + 3 * axis;
        return Math.abs(data[row]) * data[b + 12]
                + Math.abs(data[row + 1]) * data[b + 13]
                + Math.abs(data[row + 2]) * data[b + 14];
    }

    /**
     * 某个盒的真实角点（盒自身坐标系里的 ±半长，经它的旋转基变换到实体局部空间）。
     *
     * <p>不能用"中心 ± 各轴半长"代替：那是盒的**轴对齐包围盒**角点，盒一转过角度就会落到
     * 盒外面。贴合校验若拿它比，会把合格的形状判成越界。
     *
     * @param index 盒下标
     * @param sx    X 方向符号，取值 {@code -1} 或 {@code 1}
     */
    public double[] boxCorner(int index, int sx, int sy, int sz) {
        int b = index * STRIDE;
        double hx = data[b + 12] * sx;
        double hy = data[b + 13] * sy;
        double hz = data[b + 14] * sz;
        double x = data[b + 3] * hx + data[b + 4] * hy + data[b + 5] * hz;
        double y = data[b + 6] * hx + data[b + 7] * hy + data[b + 8] * hz;
        double z = data[b + 9] * hx + data[b + 10] * hy + data[b + 11] * hz;
        return new double[]{data[b] + x, data[b + 1] + y, data[b + 2] + z};
    }

    /** 某个盒的分区。 */
    public HitPart boxPart(int index) {
        return HitPart.of(parts[index]);
    }

    /**
     * 射线与整副命中形状求交。
     *
     * @param ox 起点（实体局部空间）
     * @param dx 方向，必须已归一化
     * @param maxT 最大距离
     * @return 是否命中；命中量在 {@link #hitT()} / {@link #hitPart()}
     */
    public boolean raycast(double ox, double oy, double oz,
                           double dx, double dy, double dz, double maxT) {
        return raycast(ox, oy, oz, dx, dy, dz, maxT, Double.NaN, Double.NaN,
                Double.NaN, Double.NaN, Double.NaN, Double.NaN);
    }

    /**
     * 带"原点守卫盒"的射线求交：起点落在守卫盒内一律判空。
     *
     * <p>为什么要额外给一个盒：形状是**盒的并集**，盒与盒之间有真实的缝隙（腿间、臂与躯干之间）。
     * TaCZ 用的是单个实体 AABB，起点落在 AABB 内的任何位置都判空；而只按并集判空时，
     * 实测仍有约 21.8% 的 AABB 内体积位于缝隙中，起点在那里的穿甲弹会连续多个 tick 各命中一次。
     *
     * <p>守卫盒由调用方按目标当前的实体 AABB 传入（世界坐标 → 实体局部坐标），
     * 这样"起点在体内"的判据与 TaCZ 完全一致，缝隙不再有特殊待遇。
     *
     * @param gx0 守卫盒六个面；任一为 NaN 表示不启用
     */
    public boolean raycast(double ox, double oy, double oz,
                           double dx, double dy, double dz, double maxT,
                           double gx0, double gy0, double gz0,
                           double gx1, double gy1, double gz1) {
        double lengthSqr = dx * dx + dy * dy + dz * dz;
        if (!built || !(lengthSqr > 1e-12) || !(maxT > 0)) {
            // 方向必须已归一化；零方向或非正射程直接判空，不猜调用方意图。
            clearHit();
            return false;
        }
        if (!overlapsSweep(ox, oy, oz, dx, dy, dz, maxT)) {
            // 早退必须考虑膨胀：bounds 是未膨胀的整组包围盒，
            // 射线若从"盒外但在膨胀壳内"经过，这里会直接判空，
            // 让 inflate 在那条带上完全失效（独立审查 2.1）。
            if (inflate <= 0.0 || !overlapsSweepInflated(ox, oy, oz, dx, dy, dz, maxT)) {
                clearHit();
                return false;
            }
        }
        // 实体守卫盒先判定。形状内判定合并进逐盒窄相，避免每次查询多扫一遍全部盒子。
        if (insideGuard(ox, oy, oz, gx0, gy0, gz0, gx1, gy1, gz1)) {
            clearHit();
            return false;
        }
        double endX = ox + dx * maxT;
        double endY = oy + dy * maxT;
        double endZ = oz + dz * maxT;
        double rayMinX = Math.min(ox, endX);
        double rayMinY = Math.min(oy, endY);
        double rayMinZ = Math.min(oz, endZ);
        double rayMaxX = Math.max(ox, endX);
        double rayMaxY = Math.max(oy, endY);
        double rayMaxZ = Math.max(oz, endZ);
        double boxPad = Math.max(0.0, inflate) * 1.7320508075688772 + 1e-9;
        double best = maxT;
        int bestBox = -1;
        for (int i = 0; i < parts.length; i++) {
            int boundsOffset = i * 6;
            if (rayMaxX < boxBounds[boundsOffset] - boxPad
                    || rayMinX > boxBounds[boundsOffset + 3] + boxPad
                    || rayMaxY < boxBounds[boundsOffset + 1] - boxPad
                    || rayMinY > boxBounds[boundsOffset + 4] + boxPad
                    || rayMaxZ < boxBounds[boundsOffset + 2] - boxPad
                    || rayMinZ > boxBounds[boundsOffset + 5] + boxPad) {
                continue;
            }
            double t = rayBox(ox, oy, oz, dx, dy, dz, i, best);
            if (t == ORIGIN_INSIDE) {
                clearHit();
                return false;
            }
            // 严格开区间：与 TaCZ 使用的 AABB.clip 一致（要求 0 < d0 < 射程）。
            // 起点在盒内、或终点正好贴面，都必须判未命中——否则穿甲子弹会在目标体内连续命中。
            if (t > 0 && t < maxT && (bestBox < 0 || t < best
                    || (t == best && parts[i] == HitPart.BODY.ordinal()
                        && parts[bestBox] == HitPart.HEAD.ordinal()))) {
                best = t;
                bestBox = i;
            }
        }
        if (bestBox < 0) {
            clearHit();
            return false;
        }
        hitT = best;
        hitFraction = best / maxT;
        hitBox = bestBox;
        hitPart = HitPart.of(parts[bestBox]);
        return true;
    }

    /**
     * 线段求交：子弹/箭在一步里从起点走到终点，用它比手算方向与长度更不容易出错。
     *
     * <p>射线求交本身不会"穿过"盒子：{@code maxT} 就是线段长度，所以高速弹丸也不会在两个
     * tick 之间漏掉命中，不需要额外做保守扩张。
     */
    public boolean raycastSegment(double ox, double oy, double oz,
                                  double ex, double ey, double ez) {
        return raycastSegment(ox, oy, oz, ex, ey, ez, 0.0);
    }

    /**
     * 带膨胀的线段求交。
     *
     * <p>原版投射物对候选实体做 {@code getBoundingBox().inflate(inflate)} 再 clip，
     * 箭走 6 参重载时 inflate=0.3。形状层必须提供等价能力，否则接上形状后会比原版
     * 少判 0.3 格，直接制造"打到模型却没伤害"。
     */
    public boolean raycastSegment(double ox, double oy, double oz,
                                  double ex, double ey, double ez, double inflateAmount) {
        if (!Double.isFinite(inflateAmount)) {
            clearHit();
            return false;
        }
        this.inflate = inflateAmount;
        try {
            return raycastSegmentInternal(ox, oy, oz, ex, ey, ez);
        } finally {
            this.inflate = 0.0;
        }
    }

    private boolean raycastSegmentInternal(double ox, double oy, double oz,
                                           double ex, double ey, double ez) {
        double dx = ex - ox;
        double dy = ey - oy;
        double dz = ez - oz;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length < 1e-9) {
            // 起点终点重合：AABB.clip 对零长线段返回空，这里同样判未命中。
            // "点是否在形状内"是另一个问题，用 contains()，不要混进命中路径。
            clearHit();
            return false;
        }
        return raycast(ox, oy, oz, dx / length, dy / length, dz / length, length);
    }

    private boolean insideGuard(double x, double y, double z,
                                       double x0, double y0, double z0,
                                       double x1, double y1, double z1) {
        if (Double.isNaN(x0)) {
            return false;
        }
        // 与 rayBox 一致地考虑膨胀：否则"起点在膨胀壳内"在多盒缝隙里会被漏掉，
        // 导致体内连续多次命中。（独立审查 2.2）
        double p = inflate;
        return x >= x0 - p && x <= x1 + p && y >= y0 - p && y <= y1 + p
                && z >= z0 - p && z <= z1 + p;
    }

    /**
     * 清空上一次命中的结果。
     *
     * <p>没命中时三个字段必须失效：同一副骨架会被连续查询多次（逐实体、穿透多目标），
     * 留着上一次的距离和分区，调用方就会把上一发的数据当成这一发的。
     */
    private void clearHit() {
        hitT = Double.NaN;
        hitFraction = Double.NaN;
        hitBox = -1;
        hitPart = null;
    }

    /**
     * 点是否落在**指定的那个盒**内（带容差）。
     *
     * <p>与 {@link #contains} 的区别：后者只要落在任意盒里就返回 true，本方法只认指定的盒。
     * 显示过滤要判断"这个盒是否完全被另一个盒包住"，必须能单独问某个盒。
     */
    public boolean pointInsideBox(int box, double x, double y, double z, double tolerance) {
        if (!built || box < 0 || box >= parts.length) {
            return false;
        }
        return containsBox(x, y, z, box, tolerance);
    }

    /** 点是否落在某个分区的命中形状内。 */
    public boolean containsPart(HitPart part, double x, double y, double z) {
        if (!built) {
            return false;
        }
        for (int i = 0; i < parts.length; i++) {
            if (HitPart.of(parts[i]) == part && containsBox(x, y, z, i, 0.0)) {
                return true;
            }
        }
        return false;
    }

    /** 点是否落在命中形状内（贴合度校验用）。 */
    public boolean contains(double x, double y, double z) {
        return contains(x, y, z, 0.0);
    }

    /**
     * 带容差的包含判定。
     *
     * <p>为什么必须有：盒角点与盒面在数学上正好相等，但角点是由旋转矩阵算出来的，
     * 反解回去会差 1e-16 量级，{@code <=} 就判成"在外"。用它做可视化检查时，
     * 会在完全没有缺陷的形状上标出几十个"漏判"点——**假阳性比不检查更糟**，
     * 因为它会让人去修不存在的问题。
     *
     * @param tolerance 允许外溢的距离（格），通常取 1e-6
     */
    public boolean contains(double x, double y, double z, double tolerance) {
        if (!built) {
            return false;
        }
        for (int i = 0; i < parts.length; i++) {
            if (containsBox(x, y, z, i, tolerance)) {
                return true;
            }
        }
        return false;
    }

    /** 形状是否与射线扫过的线段有包围盒交集：整条射线擦过去时直接跳过所有盒。 */
    /** 与 overlapsSweep 相同，但包围盒先按 inflate 扩张（旋转盒最坏延伸 sqrt(3)·inflate）。 */
    private boolean overlapsSweepInflated(double ox, double oy, double oz,
                                          double dx, double dy, double dz, double maxT) {
        double pad = inflate * 1.7320508075688772 + 1e-9;
        return overlapsSweepPadded(ox, oy, oz, dx, dy, dz, maxT, pad);
    }

    private boolean overlapsSweep(double ox, double oy, double oz,
                                  double dx, double dy, double dz, double maxT) {
        return overlapsSweepPadded(ox, oy, oz, dx, dy, dz, maxT, 0.0);
    }

    private boolean overlapsSweepPadded(double ox, double oy, double oz,
                                        double dx, double dy, double dz, double maxT,
                                        double pad) {
        double ex = ox + dx * maxT;
        double ey = oy + dy * maxT;
        double ez = oz + dz * maxT;
        return Math.max(ox, ex) >= bounds[0] - pad && Math.min(ox, ex) <= bounds[3] + pad
                && Math.max(oy, ey) >= bounds[1] - pad && Math.min(oy, ey) <= bounds[4] + pad
                && Math.max(oz, ez) >= bounds[2] - pad && Math.min(oz, ez) <= bounds[5] + pad;
    }

    /** 方向分量小于这个值就当作与轴平行。 */
    private static final double PARALLEL_EPS = 1e-12;
    private static final double ORIGIN_INSIDE = -2.0;

    private double rayBox(double ox, double oy, double oz,
                          double dx, double dy, double dz, int i, double maxT) {
        int b = i * STRIDE;
        double cx = data[b], cy = data[b + 1], cz = data[b + 2];
        double r00 = data[b + 3], r01 = data[b + 4], r02 = data[b + 5];
        double r10 = data[b + 6], r11 = data[b + 7], r12 = data[b + 8];
        double r20 = data[b + 9], r21 = data[b + 10], r22 = data[b + 11];
        // 半尺寸加上本次查询的膨胀量：等价于原版 AABB.inflate()。
        double hx = data[b + 12] + inflate;
        double hy = data[b + 13] + inflate;
        double hz = data[b + 14] + inflate;
        if (hx < 0 || hy < 0 || hz < 0) {
            return -1;
        }

        // 把射线搬进盒自己的坐标系：Rᵀ·(o−c) 与 Rᵀ·d，长度不变，因此 t 仍是世界距离。
        double mx = ox - cx;
        double my = oy - cy;
        double mz = oz - cz;
        double lox = r00 * mx + r10 * my + r20 * mz;
        double loy = r01 * mx + r11 * my + r21 * mz;
        double loz = r02 * mx + r12 * my + r22 * mz;
        if (Math.abs(lox) <= hx && Math.abs(loy) <= hy && Math.abs(loz) <= hz) {
            return ORIGIN_INSIDE;
        }
        double ldx = r00 * dx + r10 * dy + r20 * dz;
        double ldy = r01 * dx + r11 * dy + r21 * dz;
        double ldz = r02 * dx + r12 * dy + r22 * dz;
        // 每个轴只做一次除法：两个平面共用同一个除数。
        double ilx = Math.abs(ldx) < PARALLEL_EPS ? 0 : 1.0 / ldx;
        double ily = Math.abs(ldy) < PARALLEL_EPS ? 0 : 1.0 / ldy;
        double ilz = Math.abs(ldz) < PARALLEL_EPS ? 0 : 1.0 / ldz;

        double tmin = 0;
        double tmax = maxT;
        double t1;
        double t2;

        if (ilx == 0) {
            if (lox < -hx || lox > hx) {
                return -1;
            }
        } else {
            t1 = (-hx - lox) * ilx;
            t2 = (hx - lox) * ilx;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            if (t1 > tmin) {
                tmin = t1;
            }
            if (t2 < tmax) {
                tmax = t2;
            }
            if (tmin > tmax) {
                return -1;
            }
        }

        if (ily == 0) {
            if (loy < -hy || loy > hy) {
                return -1;
            }
        } else {
            t1 = (-hy - loy) * ily;
            t2 = (hy - loy) * ily;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            if (t1 > tmin) {
                tmin = t1;
            }
            if (t2 < tmax) {
                tmax = t2;
            }
            if (tmin > tmax) {
                return -1;
            }
        }

        if (ilz == 0) {
            if (loz < -hz || loz > hz) {
                return -1;
            }
        } else {
            t1 = (-hz - loz) * ilz;
            t2 = (hz - loz) * ilz;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            if (t1 > tmin) {
                tmin = t1;
            }
            if (t2 < tmax) {
                tmax = t2;
            }
            if (tmin > tmax) {
                return -1;
            }
        }
        // tmin 仍是 0 说明起点就在盒内：TaCZ 的 AABB.clip 在同样情况下返回空，这里必须一致。
        return tmin > 0 ? tmin : -1;
    }

    private boolean containsBox(double x, double y, double z, int i, double tolerance) {
        int b = i * STRIDE;
        double mx = x - data[b];
        double my = y - data[b + 1];
        double mz = z - data[b + 2];
        double lx = data[b + 3] * mx + data[b + 6] * my + data[b + 9] * mz;
        double ly = data[b + 4] * mx + data[b + 7] * my + data[b + 10] * mz;
        double lz = data[b + 5] * mx + data[b + 8] * my + data[b + 11] * mz;
        return Math.abs(lx) <= data[b + 12] + tolerance
                && Math.abs(ly) <= data[b + 13] + tolerance
                && Math.abs(lz) <= data[b + 14] + tolerance;
    }
}
