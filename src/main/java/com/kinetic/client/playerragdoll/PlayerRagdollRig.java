package com.kinetic.client.playerragdoll;

import com.kinetic.geckolib3.model.AnimatedGeoBone;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import it.unimi.dsi.fastutil.ints.Int2ReferenceMap;
import org.jetbrains.annotations.Nullable;

/**
 * 玩家自研布娃娃的解剖表：15 段刚体、14 个关节、每段的盒半尺寸/质量/中心。
 *
 * <p>这张表是针对 KINETIC 内置 Steve/Alex 骨架手工建模的：躯干拆成骨盆（{@code UpBody}）与
 * 胸口（{@code UpperBody}），四肢拆成上臂/前臂/手与大腿/小腿/脚。Ragdollified 的玩家骨架只有
 * 6 个刚体，而 KINETIC 模型在这些位置本来就有可弯曲的关节（胸口、手肘、膝盖、手腕、脚踝），
 * 因此这里让它们全部成为真实刚体关节，而不是视觉上的次级摆动。
 *
 * <p>坐标单位：{@code center/size} 用模型单位（1/16 格）；{@code anchor} 取子骨骼的枢轴（模型单位），
 * 运行时从模型本身读取。全部数值与内置模型 JSON 的立方体范围一致。
 *
 * <p>关节用 Jolt {@code SixDOFConstraint} 的旋转约定：约束坐标系的 X 轴是「扭转」（绕肢体长轴），
 * Y/Z 轴是「摆动」（两个弯曲方向）。各关节的 X/Y 轴在本表里显式给出（两个刚体用同一组轴，
 * 于是静止姿态下约束坐标系重合、角度为零）。
 */
public final class PlayerRagdollRig {
    public static final int BODY_COUNT = 15;
    /** 1 模型单位 = 1/16 格。 */
    public static final float MODEL_UNIT = 1f / 16f;

    private PlayerRagdollRig() {
    }

    /**
     * 一段刚体。
     *
     * @param boneName 对应的 KINETIC 骨骼名
     * @param parent   父刚体下标，-1 为根
     * @param cx,cy,cz 立方体中心（模型单位）
     * @param hx,hy,hz 半尺寸（模型单位）
     * @param mass     质量（千克尺度）
     */
    public record Body(String boneName, int parent,
                       float cx, float cy, float cz,
                       float hx, float hy, float hz,
                       float mass) {
    }

    /**
     * 一个关节。
     *
     * @param parent,child   刚体下标（child 由 parent 驱动）
     * @param axisXx..axisXz 约束 X 轴（扭转轴），模型坐标
     * @param axisYx..axisYz 约束 Y 轴，模型坐标（Z = X × Y）
     * @param twistMin,twistMax 绕 X 的角范围（度）
     * @param swingYMin,swingYMax 绕 Y 的摆动角范围（度，Pyramid）
     * @param swingZMin,swingZMax 绕 Z 的摆动角范围（度，Pyramid）
     */
    public record Joint(int parent, int child,
                        float axisXx, float axisXy, float axisXz,
                        float axisYx, float axisYy, float axisYz,
                        float twistMin, float twistMax,
                        float swingYMin, float swingYMax,
                        float swingZMin, float swingZMax) {
    }

    /**
     * 身体表。顺序：0 骨盆、1 胸口、2 头、3 右上臂、4 右前臂、5 右手、6 左上臂、7 左前臂、
     * 8 左手、9 右大腿、10 右小腿、11 右脚、12 左大腿、13 左小腿、14 左脚。
     */
    public static final Body[] BODIES = {
            new Body("UpBody", -1, 0f, 15f, 0f, 4f, 3f, 2f, 16f),
            new Body("UpperBody", 0, 0f, 21f, 0f, 4f, 3f, 2f, 14f),
            new Body("Head", 1, 0f, 28f, 0f, 4f, 4f, 4f, 5f),
            new Body("RightArm", 1, -6f, 20.5f, 0f, 2f, 3f, 2f, 2.4f),
            new Body("RightForeArm", 3, -6f, 14.5f, 0f, 2f, 3f, 2f, 1.4f),
            new Body("RightHand", 4, -5.5f, 12.5f, 0f, 0.5f, 0.5f, 1f, 1.0f),
            new Body("LeftArm", 1, 6f, 20.5f, 0f, 2f, 3f, 2f, 2.4f),
            new Body("LeftForeArm", 6, 6f, 14.5f, 0f, 2f, 3f, 2f, 1.4f),
            new Body("LeftHand", 7, 5.5f, 12.5f, 0f, 0.5f, 0.5f, 1f, 1.0f),
            new Body("RightLeg", 0, -1.9f, 9.079f, 0f, 2f, 3f, 2f, 7f),
            new Body("RightLowerLeg", 9, -1.9f, 3.079f, 0f, 2f, 3f, 2f, 3.2f),
            new Body("RightFoot", 10, -2f, 2.079f, 0f, 1f, 1f, 1f, 1f),
            new Body("LeftLeg", 0, 1.9f, 9.079f, 0f, 2f, 3f, 2f, 7f),
            new Body("LeftLowerLeg", 12, 1.9f, 3.079f, 0f, 2f, 3f, 2f, 3.2f),
            new Body("LeftFoot", 13, 2f, 2.079f, 0f, 1f, 1f, 1f, 1f),
    };

    /**
     * 关节表。顺序按父先于子；每个 child 恰好一个关节。
     *
     * <p>角度取自人体解剖的常用活动范围并与 Ragdollified 的玩家关节限制同一量级，
     * 但这里按 KINETIC 模型的真实肢段（上臂-前臂、大腿-小腿）拆开：肘/膝是单轴铰链（扭转轴 = 左右轴），
     * 肩/髋/脊椎/颈/腕/踝用「扭转 + 双轴摆动」。
     */
    public static final Joint[] JOINTS = {
            // 骨盆 → 胸口（脊柱）：扭转 = 绕 Y 的转身，摆动 Y = 前后仰，摆动 Z = 侧倾
            new Joint(0, 1, 0, 1, 0, 1, 0, 0, -10, 10, -12, 8, -10, 10),
            // 胸口 → 头（颈）
            new Joint(1, 2, 0, 1, 0, 1, 0, 0, -25, 25, -20, 15, -12, 12),
            // 胸口 → 右上臂（肩）
            new Joint(1, 3, 0, 1, 0, 1, 0, 0, -30, 30, -15, 90, -55, 55),
            // 右上臂 → 右前臂（肘，铰链：绕左右轴，负为过伸、正为屈曲）
            new Joint(3, 4, 1, 0, 0, 0, 1, 0, -5, 110, 0, 0, 0, 0),
            // 右前臂 → 右手（腕）
            new Joint(4, 5, 0, 1, 0, 1, 0, 0, -20, 20, -15, 15, -12, 12),
            // 胸口 → 左上臂（肩）
            new Joint(1, 6, 0, 1, 0, 1, 0, 0, -30, 30, -15, 90, -55, 55),
            // 左上臂 → 左前臂（肘）
            new Joint(6, 7, 1, 0, 0, 0, 1, 0, -5, 110, 0, 0, 0, 0),
            // 左前臂 → 左手（腕）
            new Joint(7, 8, 0, 1, 0, 1, 0, 0, -20, 20, -15, 15, -12, 12),
            // 骨盆 → 右大腿（髋）
            new Joint(0, 9, 0, 1, 0, 1, 0, 0, -15, 15, -15, 90, -25, 25),
            // 右大腿 → 右小腿（膝，铰链；负为屈曲）
            new Joint(9, 10, 1, 0, 0, 0, 1, 0, -110, 2, 0, 0, 0, 0),
            // 右小腿 → 右脚（踝）
            new Joint(10, 11, 0, 1, 0, 1, 0, 0, -12, 12, -20, 15, -10, 10),
            // 骨盆 → 左大腿（髋）
            new Joint(0, 12, 0, 1, 0, 1, 0, 0, -15, 15, -15, 90, -25, 25),
            // 左大腿 → 左小腿（膝）
            new Joint(12, 13, 1, 0, 0, 0, 1, 0, -110, 2, 0, 0, 0, 0),
            // 左小腿 → 左脚（踝）
            new Joint(13, 14, 0, 1, 0, 1, 0, 0, -12, 12, -20, 15, -10, 10),
    };


    /**
     * 解析到具体模型：每个刚体的骨骼下标与关节锚点（模型单位）。
     *
     * <p>锚点取子骨骼的枢轴——模型的几何数据里它就是关节转动中心（例如 {@code RightForeArm}
     * 的枢轴正好在肘部）。骨骼名不存在（换了骨架）时返回 {@code null}，调用方回退。
     */
    public static final class Resolved {
        /** 刚体下标 → 排序后的骨骼下标。 */
        public final int[] bone;
        /** 关节锚点（模型单位），按刚体下标；root（0）为 NaN。 */
        public final float[] anchorX;
        public final float[] anchorY;
        public final float[] anchorZ;

        private Resolved(int[] bone, float[] anchorX, float[] anchorY, float[] anchorZ) {
            this.bone = bone;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.anchorZ = anchorZ;
        }
    }

    /**
     * 在给定模型上解析本表；任一段的骨骼缺失即返回 {@code null}。
     */
    @Nullable
    public static Resolved resolve(AnimatedGeoModel model) {
        Int2ReferenceMap<AnimatedGeoBone> map = model.getBoneMap();
        var sorted = model.getSortedBones();
        int[] bone = new int[BODY_COUNT];
        float[] ax = new float[BODY_COUNT];
        float[] ay = new float[BODY_COUNT];
        float[] az = new float[BODY_COUNT];
        for (int i = 0; i < BODY_COUNT; i++) {
            AnimatedGeoBone animated = map.get(com.kinetic.geckolib3.core.molang.util.StringPool
                    .computeIfAbsent(BODIES[i].boneName()));
            if (animated == null) {
                return null;
            }
            bone[i] = sorted.indexOf(animated);
            if (bone[i] < 0) {
                return null;
            }
            var pivot = animated.getPivot();
            ax[i] = pivot.x;
            ay[i] = pivot.y;
            az[i] = pivot.z;
        }
        // 每个关节的锚点 = 子骨骼的枢轴；无关节的根刚体保持 NaN。
        java.util.Arrays.fill(ax, Float.NaN);
        java.util.Arrays.fill(ay, Float.NaN);
        java.util.Arrays.fill(az, Float.NaN);
        for (Joint joint : JOINTS) {
            int child = joint.child();
            var pivot = sorted.get(bone[child]).getPivot();
            ax[child] = pivot.x;
            ay[child] = pivot.y;
            az[child] = pivot.z;
        }
        return new Resolved(bone, ax, ay, az);
    }

    /** 该刚体的半尺寸换成格。 */
    public static float halfX(int body) {
        return BODIES[body].hx() * MODEL_UNIT;
    }

    public static float halfY(int body) {
        return BODIES[body].hy() * MODEL_UNIT;
    }

    public static float halfZ(int body) {
        return BODIES[body].hz() * MODEL_UNIT;
    }

    public static float centerX(int body) {
        return BODIES[body].cx() * MODEL_UNIT;
    }

    public static float centerY(int body) {
        return BODIES[body].cy() * MODEL_UNIT;
    }

    public static float centerZ(int body) {
        return BODIES[body].cz() * MODEL_UNIT;
    }
}
