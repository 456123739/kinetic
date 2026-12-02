package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旋转查询的交叉校验：一份实现用"射线逆变换"，另一份用"骨骼真旋转"。
 *
 * <p>两条路径在数学上等价，但出错方式完全不同——逆变换容易把复合顺序写反或忘了枢轴，
 * 真旋转容易在父子层级上出错。让它们互相校验，比任何一条自己测自己都可靠。
 *
 * <p>参考实现刻意用**两根骨骼**：父骨骼只带俯仰、子骨骼只带侧滚，于是世界旋转是
 * {@code Rx·Ry}，与资源里 {@code Root} 俯仰套 {@code MAllBody} 侧滚的层级一致。
 * 如果把两个角塞进同一根骨骼，{@code rebuild} 内部按 {@code Rz·Ry·Rx} 复合，顺序就反了。
 */
class RotatedHitQueryTest {

    private static final double PIVOT_Y = 0.75;
    private static final double EPS = 1e-9;

    /** 一副刻意不对称的基形：任何顺序错误都会让某个方向的命中结果翻转。 */
    private static RigTemplate asymmetricBase() {
        List<RigBone> bones = List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0));
        List<RigBox> boxes = List.of(
                new RigBox(0, 0.00, 1.60, 0.05, 0.20, 0.20, 0.20, HitPart.HEAD),
                new RigBox(0, 0.05, 1.00, -0.10, 0.28, 0.30, 0.18, HitPart.BODY),
                new RigBox(0, -0.15, 0.45, 0.20, 0.16, 0.25, 0.22, HitPart.BODY),
                new RigBox(0, 0.40, 1.10, 0.30, 0.10, 0.28, 0.10, HitPart.BODY));
        return new RigTemplate("asym", bones, boxes, 1, 1, 1);
    }

    /** 参考实现：把同样的盒挂到"父俯仰 + 子侧滚"的骨骼上，交给前向运动学真转。 */
    private static HitRig referenceRig(RigTemplate base, double pivotY, double pitch, double roll) {
        // 与资源一致的两级枢轴：Root 在脚底 (0,0,0) 做俯仰，MAllBody 在髋部 (0,pivotY,0) 做侧滚。
        List<RigBone> bones = List.of(
                new RigBone("Pitch", RigBone.ROOT, 0, 0, 0, -Math.toRadians(pitch), 0, 0),
                new RigBone("Roll", 0, 0, pivotY, 0, 0, -Math.toRadians(roll), 0));
        List<RigBox> boxes = new ArrayList<>();
        for (RigBox box : base.boxes()) {
            boxes.add(new RigBox(1, box.cx(), box.cy(), box.cz(),
                    box.hx(), box.hy(), box.hz(), box.part()));
        }
        RigTemplate rotated = new RigTemplate("ref", bones, boxes,
                base.scaleX(), base.scaleY(), base.scaleZ());
        HitRigBuilder builder = new HitRigBuilder(rotated);
        // reset() 才会把骨骼自带的静止旋转写进欧拉角；直接 rebuild() 用的是全零姿态。
        builder.reset();
        return builder.rebuild();
    }

    @Test
    void rotatedQueryMatchesForwardKinematicsForRandomRays() {
        RigTemplate base = asymmetricBase();
        HitRig baseRig = new HitRigBuilder(base).rebuild();
        RotatedHitQuery query = new RotatedHitQuery(baseRig, PIVOT_Y);

        Random random = new Random(20261203L);
        int hits = 0;
        for (int i = 0; i < 4000; i++) {
            double pitch = random.nextDouble() * 360 - 180;
            double roll = random.nextDouble() * 360 - 180;
            query.setAngles(pitch, roll);
            HitRig reference = referenceRig(base, PIVOT_Y, pitch, roll);

            // 射线必须穿过参考形状的包围盒中心，否则两枢轴旋转会把身体甩到采样区外，
            // 大量样本变成"两边都空"，断言就退化成恒真。
            double cx = (reference.minX() + reference.maxX()) / 2 + (random.nextDouble() - 0.5) * 0.6;
            double cy = (reference.minY() + reference.maxY()) / 2 + (random.nextDouble() - 0.5) * 0.6;
            double cz = (reference.minZ() + reference.maxZ()) / 2 + (random.nextDouble() - 0.5) * 0.6;
            double dx = random.nextDouble() * 2 - 1;
            double dy = random.nextDouble() * 2 - 1;
            double dz = random.nextDouble() * 2 - 1;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz) + 1e-9;
            double ox = cx - dx / len * 6;
            double oy = cy - dy / len * 6;
            double oz = cz - dz / len * 6;
            double ex = cx + dx / len * 6;
            double ey = cy + dy / len * 6;
            double ez = cz + dz / len * 6;

            boolean a = query.querySegment(ox, oy, oz, ex, ey, ez);
            boolean b = reference.raycastSegment(ox, oy, oz, ex, ey, ez);
            assertEquals(b, a, "角度(" + pitch + "," + roll + ") 射线 " + ox + "," + oy + "," + oz
                    + " → " + ex + "," + ey + "," + ez);
            if (a) {
                hits++;
                assertEquals(reference.hitT(), query.hitT(), 1e-9, "命中距离不一致");
                assertEquals(reference.hitPart(), query.hitPart(), "分区不一致");
            }
        }
        // 抽样必须真的打到形状，否则"全都没命中"也能让断言通过。
        assertTrue(hits > 200, "命中样本太少: " + hits);
    }

    /** 反序参考：父侧滚、子俯仰，用来证明复合顺序确实可被区分。 */
    private static HitRig referenceReversed(RigTemplate base, double pivotY, double pitch, double roll) {
        List<RigBone> bones = List.of(
                new RigBone("Roll", RigBone.ROOT, 0, pivotY, 0, 0, -Math.toRadians(roll), 0),
                new RigBone("Pitch", 0, 0, 0, 0, -Math.toRadians(pitch), 0, 0));
        List<RigBox> boxes = new ArrayList<>();
        for (RigBox box : base.boxes()) {
            boxes.add(new RigBox(1, box.cx(), box.cy(), box.cz(),
                    box.hx(), box.hy(), box.hz(), box.part()));
        }
        HitRigBuilder builder = new HitRigBuilder(new RigTemplate("rev", bones, boxes,
                base.scaleX(), base.scaleY(), base.scaleZ()));
        builder.reset();
        return builder.rebuild();
    }

    @Test
    void identityRotationEqualsBaseShape() {
        RigTemplate base = asymmetricBase();
        HitRig baseRig = new HitRigBuilder(base).rebuild();
        RotatedHitQuery query = new RotatedHitQuery(baseRig, PIVOT_Y);
        query.setAngles(0, 0);
        assertTrue(query.querySegment(0, 1.6, -3, 0, 1.6, 3));
        assertEquals(HitPart.HEAD, query.hitPart());
    }

    @Test
    void pitchAndRollComposeInResourceOrder() {
        // 顺序是否正确不靠手推坐标判断：拿"父俯仰 + 子侧滚"（资源层级）与"父侧滚 + 子俯仰"
        // 两份参考实现做对照，确认查询与前者一致、且与后者确实不同——否则这条测例对顺序不敏感。
        RigTemplate base = asymmetricBase();
        HitRig baseRig = new HitRigBuilder(base).rebuild();
        RotatedHitQuery query = new RotatedHitQuery(baseRig, PIVOT_Y);
        query.setAngles(90, 90);

        HitRig expected = referenceRig(base, PIVOT_Y, 90, 90);
        HitRig reversed = referenceReversed(base, PIVOT_Y, 90, 90);

        int agree = 0;
        int differFromReversed = 0;
        double cx = (expected.minX() + expected.maxX()) / 2;
        double cy = (expected.minY() + expected.maxY()) / 2;
        double cz = (expected.minZ() + expected.maxZ()) / 2;
        for (int i = 0; i < 600; i++) {
            double a = cx + (i % 25) * 0.06 - 0.72;
            double b = cz + (i % 19) * 0.06 - 0.54;
            double y = cy + ((i / 25) % 7) * 0.08 - 0.24;
            boolean q = query.querySegment(a, y, b - 4, a, y, b + 4);
            boolean e = expected.raycastSegment(a, y, b - 4, a, y, b + 4);
            boolean r = reversed.raycastSegment(a, y, b - 4, a, y, b + 4);
            assertEquals(e, q, "与资源层级不一致: i=" + i);
            if (q) {
                agree++;
            }
            if (e != r) {
                differFromReversed++;
            }
        }
        assertTrue(agree > 20, "命中样本太少: " + agree);
        assertTrue(differFromReversed > 0, "反序参考给出了完全相同的结果，说明这条测例对复合顺序不敏感");
    }

    @Test
    void defaultQueryIsIdentityAndSafeBeforeAnyAngleIsSet() {
        RigTemplate base = asymmetricBase();
        HitRig baseRig = new HitRigBuilder(base).rebuild();
        RotatedHitQuery query = new RotatedHitQuery(baseRig, PIVOT_Y);
        // 不调用 setAngles 也必须可用：内部已按 0 初始化。
        assertTrue(query.querySegment(0, 1.6, -3, 0, 1.6, 3));
        assertEquals(3 - 0.15, query.hitT(), 1e-9);
    }

    @Test
    void pitchTurnsAboutTheFeetNotTheHip() {
        // 资源层级是 Root(枢轴在脚底) 俯仰、MAllBody(枢轴在髋部) 侧滚。把俯仰也绕髋部转，
        // θx=90° 时整副身体偏出约 1.06 格。注意不能用"绕 Y 轴"测枢轴——Y 轴上的点是不动点，
        // 俯仰与侧滚会给出完全一样的结果，那正是这条测例上一版写成空断言的原因。
        RigTemplate base = asymmetricBase();
        HitRig baseRig = new HitRigBuilder(base).rebuild();
        RotatedHitQuery query = new RotatedHitQuery(baseRig, PIVOT_Y);
        query.setAngles(90, 0);

        HitRig correct = referenceRig(base, PIVOT_Y, 90, 0);
        HitRig wrongPivot = referencePitchAboutHip(base, PIVOT_Y, 90);

        int agreeCorrect = 0;
        int differWrong = 0;
        for (int i = 0; i < 800; i++) {
            double x = (i % 20) * 0.1 - 1.0;
            double z = (i / 20) * 0.12 - 2.4;
            boolean q = query.querySegment(x, 0.75, z, -x, 0.75, -z);
            if (q == correct.raycastSegment(x, 0.75, z, -x, 0.75, -z)) {
                agreeCorrect++;
            }
            if (q != wrongPivot.raycastSegment(x, 0.75, z, -x, 0.75, -z)) {
                differWrong++;
            }
        }
        assertEquals(800, agreeCorrect, "与\"俯仰绕脚底\"的参考不一致");
        assertTrue(differWrong > 0, "绕髋部的反例结果完全相同，测例对枢轴位置不敏感");
    }

    /** 反例：俯仰也绕髋部（错误层级），用来证明测例能区分枢轴。 */
    private static HitRig referencePitchAboutHip(RigTemplate base, double pivotY, double pitch) {
        List<RigBone> bones = List.of(
                new RigBone("Pitch", RigBone.ROOT, 0, pivotY, 0, -Math.toRadians(pitch), 0, 0));
        List<RigBox> boxes = new ArrayList<>();
        for (RigBox box : base.boxes()) {
            boxes.add(new RigBox(0, box.cx(), box.cy(), box.cz(),
                    box.hx(), box.hy(), box.hz(), box.part()));
        }
        HitRigBuilder builder = new HitRigBuilder(new RigTemplate("hip", bones, boxes,
                base.scaleX(), base.scaleY(), base.scaleZ()));
        builder.reset();
        return builder.rebuild();
    }
}
