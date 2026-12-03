package com.kinetic.hitbox;

/**
 * 校核与探针用的参考姿态。
 *
 * <p>这些姿态不是生产运行时的姿态来源（运行时的姿态由游戏状态推导），而是把"模型躺平、侧躺之后
 * 到底长什么样"固定下来，供测试、投影面积探针与文档配图使用。放在主源码里是为了让测试与探针
 * 共用同一份定义，不会各写一套而悄悄漂移。
 *
 * <p>侧躺的系数直接取自内置动画 {@code prone:action:idle}：
 * {@code MAllBody.rotation.y = 70.0000*kinetic.prone_roll}、
 * {@code MAllBody.position.z = (1.3075)*math.pow(kinetic.prone_roll,0.2500)}。
 */
public final class RigPoses {

    /** 侧躺满进度时腰部的偏航角（度），与 {@code prone:action:idle} 一致。 */
    public static final double SIDE_ROLL_DEGREES = 70.0;
    /** 侧躺满进度时腰部的纵向位移（模型单位），与 {@code prone:action:idle} 一致。 */
    public static final double SIDE_ROLL_SHIFT = 1.3075;
    /** 动画里该位移的指数。 */
    public static final double SIDE_ROLL_SHIFT_POWER = 0.25;

    private RigPoses() {
    }

    /** 把整副骨架放平：有 `Root` 就转它，没有就转所有根骨骼。 */
    private static void rotateLying(HitRigBuilder builder) {
        if (builder.rotate("Root", 90, 0, 0)) {
            return;
        }
        RigBone[] bones = builder.template().bones();
        boolean any = false;
        for (int i = 0; i < bones.length; i++) {
            if (bones[i].parent() == RigBone.ROOT) {
                builder.rotate(i, 90, 0, 0);
                any = true;
            }
        }
        if (!any) {
            throw new IllegalStateException("模型没有任何根骨骼，无法摆出卧姿");
        }
    }

    /** 与 {@link #rotateLying} 对应的平移。 */
    private static void translateLying(HitRigBuilder builder, double x, double y, double z) {
        if (builder.translate("Root", x, y, z)) {
            return;
        }
        RigBone[] bones = builder.template().bones();
        for (int i = 0; i < bones.length; i++) {
            if (bones[i].parent() == RigBone.ROOT) {
                builder.translate(i, x, y, z);
            }
        }
    }

    /** 站立：所有骨骼归零。 */
    public static HitRig standing(HitRigBuilder builder) {
        builder.reset();
        return builder.rebuild();
    }

    /**
     * 卧姿（趴下）：整副骨架绕 X 轴放平，并把身体**居中**到原点上方。
     *
     * <p>居中是关键：原版爬行把玩家压进 0.6×0.6×0.6 的箱子，画面上身体是围着实体原点铺开的，
     * 不是从脚底往前伸。不居中的话，任何"箱子没盖住身体"的结论都会被夸大。
     */
    public static HitRig lying(HitRigBuilder builder) {
        return lying(builder, 0.0);
    }

    /**
     * 卧姿 + 侧躺进度。
     *
     * @param roll 0 = 平躺，1 = 完全侧躺（换弹、打药、扔雷时的姿势）
     */
    public static HitRig lying(HitRigBuilder builder, double roll) {
        if (roll < 0 || roll > 1) {
            throw new IllegalArgumentException("roll must be in [0,1]: " + roll);
        }
        builder.reset();
        rotateLying(builder);
        if (roll > 0) {
            builder.rotate("MAllBody", 0, SIDE_ROLL_DEGREES * roll, 0);
            builder.translate("MAllBody", 0, 0,
                    SIDE_ROLL_SHIFT * Math.pow(roll, SIDE_ROLL_SHIFT_POWER));
        }
        HitRig rig = builder.rebuild();

        // 位移量由实测包围盒反推，不写死常数，模型换了也成立。
        double unitsToBlocks = builder.template().unitsToBlocks();
        double centerZ = (rig.minZ() + rig.maxZ()) * 0.5;
        double centerX = (rig.minX() + rig.maxX()) * 0.5;
        double lift = -rig.minY();
        translateLying(builder, -centerX / unitsToBlocks, lift / unitsToBlocks,
                -centerZ / unitsToBlocks);
        return builder.rebuild();
    }
}
