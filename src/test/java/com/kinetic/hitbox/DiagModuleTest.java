package com.kinetic.hitbox;

import com.kinetic.playground.diag.Compare;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 诊断模块本身的自检：它必须**能失败**。
 *
 * <p>一张不能失败的图等于没画。这里用合成骨架验证 {@link Compare} 在四种情形下的反应：
 * 完全重合 → 全 0；整体偏移 → 漏判与多判同时出现；缩小 → 只漏判；放大 → 只多判。
 * 任何一条不成立，说明诊断图对真实缺陷无感，必须停下修模块，而不是拿它去审代码。
 */
class DiagModuleTest {

    /** 一个 0.5×1×0.5 的盒，中心在指定位置。 */
    private static RigTemplate single(double cx, double cy, double cz, double half) {
        RigBone bone = new RigBone("Only", RigBone.ROOT, 0, 0, 0, 0, 0, 0);
        RigBox box = new RigBox(0, cx, cy, cz, half, half, half, HitPart.BODY);
        return new RigTemplate("synthetic", List.of(bone), List.of(box), 1, 1, 1);
    }

    private static RigTemplate box(double cx, double cy, double cz,
                                   double hx, double hy, double hz) {
        RigBone bone = new RigBone("Only", RigBone.ROOT, 0, 0, 0, 0, 0, 0);
        return new RigTemplate("synthetic", List.of(bone),
                List.of(new RigBox(0, cx, cy, cz, hx, hy, hz, HitPart.BODY)), 1, 1, 1);
    }

    private static HitRig rig(double cx, double cy, double cz, double half) {
        return new HitRigBuilder(single(cx, cy, cz, half)).rebuild();
    }

    @Test
    void identicalShapesReportNothing() {
        Compare.Result result = Compare.of(rig(0, 1, 0, 0.25), rig(0, 1, 0, 0.25));
        assertTrue(result.clean(),
                "完全重合时必须全 0，实际 漏判 " + result.missed().size()
                        + " / 多判 " + result.extra().size());
    }

    @Test
    void shiftedShapeReportsBothKinds() {
        // 参照整体偏移 0.1 格：形状既盖不到参照的一部分，也露出参照之外的一部分。
        Compare.Result result = Compare.of(rig(0.1, 1, 0, 0.25), rig(0, 1, 0, 0.25));
        assertTrue(result.missed().size() > 0, "偏移必须产生漏判点");
        assertTrue(result.extra().size() > 0, "偏移必须产生多判点");
    }

    @Test
    void smallerShapeReportsOnlyMissed() {
        Compare.Result result = Compare.of(rig(0, 1, 0, 0.2), rig(0, 1, 0, 0.25));
        assertTrue(result.missed().size() > 0, "缩小必须产生漏判点");
        assertEquals(0, result.extra().size(), "缩小不该产生多判点");
    }

    @Test
    void largerShapeReportsOnlyExtra() {
        Compare.Result result = Compare.of(rig(0, 1, 0, 0.3), rig(0, 1, 0, 0.25));
        assertTrue(result.extra().size() > 0, "放大必须产生多判点");
        assertEquals(0, result.missed().size(), "放大不该产生漏判点");
    }

    @Test
    void cornerCheckIsBlindToUnionFillButVolumeIsNot() {
        // 两个相距 2 格的立方体，被一个把它们连起来的盒覆盖：
        // 角点全在两端，角点法报 0/0，但中间 2 格宽的空气全是多判。
        // 这条用例锁的是"角点法有盲区、体积法能看见"，防止有人只留角点法就宣称"多判为 0"。
        RigTemplate twoCubes = new RigTemplate("two", List.of(new RigBone("Only", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(new RigBox(0, -1, 0.5, 0, 0.5, 0.5, 0.5, HitPart.BODY),
                        new RigBox(0, 1, 0.5, 0, 0.5, 0.5, 0.5, HitPart.BODY)),
                1, 1, 1);
        // 并集盒必须**正好**是两个立方体的 AABB（x 半长 1.5、y/z 半长 0.5），
        // 这样它的 8 个角点恰好落在两个小立方体的角上，角点法才会完全看不出问题。
        RigTemplate merged = box(0, 0.5, 0, 1.5, 0.5, 0.5);
        HitRig shape = new HitRigBuilder(merged).rebuild();
        HitRig mesh = new HitRigBuilder(twoCubes).rebuild();

        Compare.Result corners = Compare.of(shape, mesh);
        assertTrue(corners.clean(), "角点法对并集填缝无感（这正是它的盲区）");

        Compare.Volume volume = Compare.volumes(shape, mesh, 48);
        // 并集盒 3×1×1，两个立方体合计 2×1×1，多判比例按构造就是 1/3。
        assertTrue(volume.extraRatio() > 0.30,
                "体积法必须看见并集填缝，实测多判比例 " + volume.extraRatio());
        assertEquals(0, volume.missing(), "并集盒完全罩住两个立方体，不该有漏判");
    }

    @Test
    void toleranceSuppressesPhantomMarkers() {
        // 偏移 1e-9 格：远小于容差，不该报任何东西。这条锁住"假阳性"那一类错误。
        Compare.Result result = Compare.of(rig(1e-9, 1, 0, 0.25), rig(0, 1, 0, 0.25), Compare.EPS);
        assertTrue(result.clean(), "容差内不该报任何标记");
    }
}
