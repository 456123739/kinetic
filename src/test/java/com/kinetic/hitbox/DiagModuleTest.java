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
    void toleranceSuppressesPhantomMarkers() {
        // 偏移 1e-9 格：远小于容差，不该报任何东西。这条锁住"假阳性"那一类错误。
        Compare.Result result = Compare.of(rig(1e-9, 1, 0, 0.25), rig(0, 1, 0, 0.25), Compare.EPS);
        assertTrue(result.clean(), "容差内不该报任何标记");
    }
}
