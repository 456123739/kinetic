package com.kinetic.hitbox;

import java.util.List;
import java.util.Objects;

/**
 * 一个模型对应的命中骨架模板：骨骼表 + 挂在骨骼上的原语，全部在模型静止空间。
 *
 * <p>模板是**构建期烘焙**的产物：从模型几何（Bedrock geometry）里认出头部、躯干、四肢的骨骼，
 * 把它们的立方体拟合成盒或胶囊。运行期只做一次前向运动学（几条三角函数）就能得到当帧的命中形状，
 * 不需要每帧求值 Molang 动画，也不需要把骨骼矩阵传输到对端。
 *
 * <p>贴合性不靠逐帧拟合，而靠结构：每一块几何体与覆盖它的原语挂在**同一根骨骼**上，
 * 骨骼怎么转，两者一起转。因此在静止姿态下测得的偏差在任意姿态下都成立，只剩关节处的近似。
 */
public final class RigTemplate {

    private final String modelKey;
    private final RigBone[] bones;
    private final RigBox[] primitives;
    private final double scaleX;
    private final double scaleY;
    private final double scaleZ;

    /**
     * @param modelKey   模型标识（用于日志与诊断）
     * @param bones      骨骼表，父骨骼必须排在使用它的骨骼之前
     * @param primitives 命中形状盒
     * @param scaleX     X 轴：模型单位 → 格（含模型自身的 width_scale）
     * @param scaleY     Y 轴：同上（含 height_scale）
     * @param scaleZ     Z 轴：与 X 同比例
     */
    public RigTemplate(String modelKey, List<RigBone> bones, List<RigBox> primitives,
                       double scaleX, double scaleY, double scaleZ) {
        this.modelKey = Objects.requireNonNull(modelKey, "modelKey");
        for (double scale : new double[]{scaleX, scaleY, scaleZ}) {
            if (!(scale > 0) || !Double.isFinite(scale)) {
                throw new IllegalArgumentException("scale must be positive: "
                        + scaleX + "," + scaleY + "," + scaleZ);
            }
        }
        this.scaleX = scaleX;
        this.scaleY = scaleY;
        this.scaleZ = scaleZ;
        this.bones = bones.toArray(new RigBone[0]);
        this.primitives = primitives.toArray(new RigBox[0]);
        for (int i = 0; i < this.bones.length; i++) {
            int parent = this.bones[i].parent();
            if (parent >= i) {
                throw new IllegalArgumentException("parent must precede child: " + this.bones[i].name());
            }
        }
        for (RigBox box : this.primitives) {
            if (box.bone() >= this.bones.length) {
                throw new IllegalArgumentException("box bone out of range: " + box);
            }
        }
    }

    public String modelKey() {
        return modelKey;
    }

    public RigBone[] bones() {
        return bones.clone();
    }

    /** 只读访问，供构建器遍历。 */
    RigBone[] boneArray() {
        return bones;
    }

    public RigBox[] boxes() {
        return primitives.clone();
    }

    RigBox[] boxArray() {
        return primitives;
    }

    /** 单一换算（宽高一致时使用）；三轴不等时请用 {@link #scaleX()} 等。 */
    public double unitsToBlocks() {
        return scaleX;
    }

    public double scaleX() {
        return scaleX;
    }

    public double scaleY() {
        return scaleY;
    }

    public double scaleZ() {
        return scaleZ;
    }

    public int boneCount() {
        return bones.length;
    }

    public int boxCount() {
        return primitives.length;
    }

    /** 按名字找骨骼，找不到返回 -1。 */
    public int indexOf(String name) {
        for (int i = 0; i < bones.length; i++) {
            if (bones[i].name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /** 是否有某个分区的原语（校验用）。 */
    public boolean hasPart(HitPart part) {
        for (RigBox box : primitives) {
            if (box.part() == part) {
                return true;
            }
        }
        return false;
    }

    /** 该分区的原语个数。 */
    public int countPart(HitPart part) {
        int count = 0;
        for (RigBox box : primitives) {
            if (box.part() == part) {
                count++;
            }
        }
        return count;
    }
}
