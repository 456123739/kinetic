package com.kinetic.hitbox;

/**
 * 把一份静止姿态的 {@link RigTemplate} 按当前骨骼姿态算成 {@link HitRig}。
 *
 * <p>一次构建＝每根骨骼一次 3×3 旋转、一次矩阵相乘、每个盒一次点变换。人形骨架约 10 根骨骼、
 * 11 个盒，合计两三百次浮点运算，量级与一次实体包围盒求交相当。
 *
 * <p>构建器是**可复用**的：数组在构造时按模板大小分配，之后每次 {@link #rebuild()} 原地重写，
 * 运行期不因命中检测产生垃圾。一个实体一个构建器，只在服务端线程或客户端渲染线程使用。
 */
public final class HitRigBuilder {

    private final RigTemplate template;
    private final double[] world;
    private final double[] euler;
    private final double[] offset;
    private final HitRig rig;
    private final double scaleX;
    private final double scaleY;
    private final double scaleZ;

    public HitRigBuilder(RigTemplate template) {
        this.template = template;
        this.world = new double[template.boneCount() * 12];
        this.euler = new double[template.boneCount() * 3];
        this.offset = new double[template.boneCount() * 3];
        this.rig = new HitRig(template);
        this.scaleX = template.scaleX();
        this.scaleY = template.scaleY();
        this.scaleZ = template.scaleZ();
    }

    public RigTemplate template() {
        return template;
    }

    /**
     * 取得**同一份**由本构建器拥有、会被后续 {@link #rebuild()} 原地覆盖的结果对象。
     *
     * <p>刻意不复制：命中检测每 tick 每实体都要重算，复制会直接把开销变成分配。
     * 代价是调用方不能跨姿态保存这个引用——需要两个姿态同时存在时，用两个构建器。
     * 这条约束踩过：把同一构建器的两次 {@link #rebuild()} 分别当成"站立"和"趴下"，
     * 结果两次拿到的都是最后那次姿态。
     */
    public HitRig rig() {
        return rig;
    }

    /** 清空姿态：所有骨骼回到静止姿态（含模型自带的骨骼旋转）。 */
    public void reset() {
        RigBone[] bones = template.boneArray();
        for (int i = 0; i < bones.length; i++) {
            int e = i * 3;
            euler[e] = bones[i].restRotX();
            euler[e + 1] = bones[i].restRotY();
            euler[e + 2] = bones[i].restRotZ();
        }
        java.util.Arrays.fill(offset, 0.0);
    }

    /**
     * 设置某根骨骼的欧拉角。参数是**动画/模型 JSON 里的原始度数**，不是渲染空间的角：
     * 渲染侧对 X 取镜像、对 rx/ry 取反、rz 不动，这里做同一套换算。
     */
    public void rotate(int bone, double xDegrees, double yDegrees, double zDegrees) {
        int i = bone * 3;
        euler[i] = -Math.toRadians(xDegrees);
        euler[i + 1] = -Math.toRadians(yDegrees);
        euler[i + 2] = Math.toRadians(zDegrees);
    }

    /**
     * 读出某根骨骼当前的旋转，单位与符号都还原成**模型 JSON 的原始度数**。
     *
     * <p>供动画层叠使用：{@code prone} 那类动作会写 {@code bone_rot('X').x*(1-roll)+c*roll}，
     * 下游层必须先读到上游层留下的角度。
     */
    public double[] rotationOf(int bone) {
        int i = bone * 3;
        return new double[]{
                -Math.toDegrees(euler[i]),
                -Math.toDegrees(euler[i + 1]),
                Math.toDegrees(euler[i + 2])};
    }

    /** 按名字设置骨骼旋转；名字不存在时返回 false，调用方据此决定是否降级。 */
    public boolean rotate(String bone, double xDegrees, double yDegrees, double zDegrees) {
        int index = template.indexOf(bone);
        if (index < 0) {
            return false;
        }
        rotate(index, xDegrees, yDegrees, zDegrees);
        return true;
    }

    /** 设置某根骨骼在父空间里的平移（模型单位）。 */
    public void translate(int bone, double x, double y, double z) {
        int i = bone * 3;
        offset[i] = x;
        offset[i + 1] = y;
        offset[i + 2] = z;
    }

    /** 按名字设置平移；名字不存在时返回 false。 */
    public boolean translate(String bone, double x, double y, double z) {
        int index = template.indexOf(bone);
        if (index < 0) {
            return false;
        }
        translate(index, x, y, z);
        return true;
    }

    /**
     * 前向运动学并写入命中盒。
     *
     * <p>坐标从模型单位换算成格，结果位于实体局部空间（原点在脚底）。调用方如需世界空间，
     * 只需在求交前把射线搬进这个空间，不必再变换整副形状。
     */
    /**
     * 按当前欧拉角重算整副形状。
     *
     * <p><b>不会自动 {@link #reset()}</b>：新建的构建器欧拉角全为零，直接 rebuild 会**忽略骨骼
     * 自带的静止旋转**，得到一副"所有骨骼都不转"的形状。要用静止姿态就必须先 reset——
     * 这个坑在旋转交叉校验里踩过一次，症状是参考实现永远返回未旋转的结果。
     */
    public HitRig rebuild() {
        // 先失效：重建失败时绝不能留着上一次的 built=true，否则上层会拿一副过期形状继续判定。
        rig.invalidate();
        RigBone[] bones = template.boneArray();
        for (int i = 0; i < bones.length; i++) {
            RigBone bone = bones[i];
            int e = i * 3;
            double x = euler[e];
            double y = euler[e + 1];
            double z = euler[e + 2];

            double r00;
            double r01;
            double r02;
            double r10;
            double r11;
            double r12;
            double r20;
            double r21;
            double r22;
            if (x == 0 && y == 0 && z == 0) {
                // 绝大多数骨骼在绝大多数帧里不转：省掉六次三角函数。
                r00 = 1;
                r01 = 0;
                r02 = 0;
                r10 = 0;
                r11 = 1;
                r12 = 0;
                r20 = 0;
                r21 = 0;
                r22 = 1;
            } else {
                double cx = Math.cos(x);
                double sx = Math.sin(x);
                double cy = Math.cos(y);
                double sy = Math.sin(y);
                double cz = Math.cos(z);
                double sz = Math.sin(z);

                // R = Rz·Ry·Rx，与渲染侧的 rotationZYX 一致。
                r00 = cz * cy;
                r01 = cz * sy * sx - sz * cx;
                r02 = cz * sy * cx + sz * sx;
                r10 = sz * cy;
                r11 = sz * sy * sx + cz * cx;
                r12 = sz * sy * cx - cz * sx;
                r20 = -sy;
                r21 = cy * sx;
                r22 = cy * cx;
            }

            // 骨内变换：绕枢轴旋转，再叠加父空间平移。t = pivot + position − R·pivot。
            double px = bone.pivotX();
            double py = bone.pivotY();
            double pz = bone.pivotZ();
            double tx = px + offset[e] - (r00 * px + r01 * py + r02 * pz);
            double ty = py + offset[e + 1] - (r10 * px + r11 * py + r12 * pz);
            double tz = pz + offset[e + 2] - (r20 * px + r21 * py + r22 * pz);

            int w = i * 12;
            if (bone.parent() < 0) {
                world[w] = r00;
                world[w + 1] = r01;
                world[w + 2] = r02;
                world[w + 3] = r10;
                world[w + 4] = r11;
                world[w + 5] = r12;
                world[w + 6] = r20;
                world[w + 7] = r21;
                world[w + 8] = r22;
                world[w + 9] = tx;
                world[w + 10] = ty;
                world[w + 11] = tz;
            } else {
                int p = bone.parent() * 12;
                double p00 = world[p];
                double p01 = world[p + 1];
                double p02 = world[p + 2];
                double p10 = world[p + 3];
                double p11 = world[p + 4];
                double p12 = world[p + 5];
                double p20 = world[p + 6];
                double p21 = world[p + 7];
                double p22 = world[p + 8];
                world[w] = p00 * r00 + p01 * r10 + p02 * r20;
                world[w + 1] = p00 * r01 + p01 * r11 + p02 * r21;
                world[w + 2] = p00 * r02 + p01 * r12 + p02 * r22;
                world[w + 3] = p10 * r00 + p11 * r10 + p12 * r20;
                world[w + 4] = p10 * r01 + p11 * r11 + p12 * r21;
                world[w + 5] = p10 * r02 + p11 * r12 + p12 * r22;
                world[w + 6] = p20 * r00 + p21 * r10 + p22 * r20;
                world[w + 7] = p20 * r01 + p21 * r11 + p22 * r21;
                world[w + 8] = p20 * r02 + p21 * r12 + p22 * r22;
                world[w + 9] = p00 * tx + p01 * ty + p02 * tz + world[p + 9];
                world[w + 10] = p10 * tx + p11 * ty + p12 * tz + world[p + 10];
                world[w + 11] = p20 * tx + p21 * ty + p22 * tz + world[p + 11];
            }
        }

        RigBox[] boxes = template.boxArray();
        double[] data = rig.data();
        byte[] parts = rig.parts();
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;

        for (int i = 0; i < boxes.length; i++) {
            RigBox box = boxes[i];
            int w = box.bone() * 12;
            int b = i * HitRig.STRIDE;
            parts[i] = (byte) box.part().ordinal();

            double cx = transformX(w, box.cx(), box.cy(), box.cz());
            double cy = transformY(w, box.cx(), box.cy(), box.cz());
            double cz = transformZ(w, box.cx(), box.cy(), box.cz());
            data[b] = cx * scaleX;
            data[b + 1] = cy * scaleY;
            data[b + 2] = cz * scaleZ;
            data[b + 3] = world[w];
            data[b + 4] = world[w + 1];
            data[b + 5] = world[w + 2];
            data[b + 6] = world[w + 3];
            data[b + 7] = world[w + 4];
            data[b + 8] = world[w + 5];
            data[b + 9] = world[w + 6];
            data[b + 10] = world[w + 7];
            data[b + 11] = world[w + 8];
            data[b + 12] = box.hx() * scaleX;
            data[b + 13] = box.hy() * scaleY;
            data[b + 14] = box.hz() * scaleZ;

            // 世界轴上的半投影：|R|·h，用于求整体包围盒。
            double hx = box.hx() * scaleX;
            double hy = box.hy() * scaleY;
            double hz = box.hz() * scaleZ;
            double ex = Math.abs(world[w]) * hx
                    + Math.abs(world[w + 1]) * hy
                    + Math.abs(world[w + 2]) * hz;
            double ey = Math.abs(world[w + 3]) * hx
                    + Math.abs(world[w + 4]) * hy
                    + Math.abs(world[w + 5]) * hz;
            double ez = Math.abs(world[w + 6]) * hx
                    + Math.abs(world[w + 7]) * hy
                    + Math.abs(world[w + 8]) * hz;
            double scx = cx * scaleX;
            double scy = cy * scaleY;
            double scz = cz * scaleZ;
            minX = Math.min(minX, scx - ex);
            minY = Math.min(minY, scy - ey);
            minZ = Math.min(minZ, scz - ez);
            maxX = Math.max(maxX, scx + ex);
            maxY = Math.max(maxY, scy + ey);
            maxZ = Math.max(maxZ, scz + ez);
            rig.setBoxBounds(i, scx - ex, scy - ey, scz - ez,
                    scx + ex, scy + ey, scz + ez);
        }

        if (boxes.length == 0) {
            minX = minY = minZ = maxX = maxY = maxZ = 0;
        }
        // 任何非有限值（NaN / ±Inf）都让整副形状不可用：NaN 会让线段求交全部返回未命中，
        // 上层看到 isBuilt=true 就会跳过 TaCZ 回退，表现正是"打中模型却没伤害"。
        if (allFinite(data)) {
            rig.setBounds(minX, minY, minZ, maxX, maxY, maxZ);
            // 整组盒都写完之后才发布：在此之前 rig() 拿到的形状必须被判为不可查询。
            rig.markBuilt();
        }
        return rig;
    }

    /** 整副形状里出现任何非有限值都不可用（NaN 会让求交全部判空，上层却以为形状正常）。 */
    private static boolean allFinite(double[] values) {
        for (double value : values) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private double transformX(int w, double x, double y, double z) {
        return world[w] * x + world[w + 1] * y + world[w + 2] * z + world[w + 9];
    }

    private double transformY(int w, double x, double y, double z) {
        return world[w + 3] * x + world[w + 4] * y + world[w + 5] * z + world[w + 10];
    }

    private double transformZ(int w, double x, double y, double z) {
        return world[w + 6] * x + world[w + 7] * y + world[w + 8] * z + world[w + 11];
    }
}
