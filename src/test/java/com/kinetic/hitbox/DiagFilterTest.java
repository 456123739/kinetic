package com.kinetic.hitbox;

import com.kinetic.playground.diag.Compare;
import com.kinetic.playground.diag.DiagFilter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 显示过滤必须是**可证明无害**的：被隐去的盒都完全落在另一个同分区盒内。
 *
 * <p>这条保证的意义：图上少了几个盒，但求交结果一个 bit 都不会变。
 * 如果哪天过滤规则写错（比如按名字过滤、或允许跨分区包含），这条会红。
 */
class DiagFilterTest {

    private static HitRig rig() {
        return new HitRigBuilder(PerBoneBoxes.bakePerCube(
                "2_steve", PerBoneBoxesTestSupport.bones())).rebuild();
    }

    @Test
    void everyHiddenBoxIsFullyInsideAnotherBoxOfTheSamePart() {
        HitRig rig = rig();
        int[] visible = DiagFilter.visible(rig);
        List<Integer> hidden = new ArrayList<>();
        for (int i = 0; i < rig.boxCount(); i++) {
            boolean shown = false;
            for (int v : visible) {
                if (v == i) {
                    shown = true;
                    break;
                }
            }
            if (!shown) {
                hidden.add(i);
            }
        }
        assertFalse(hidden.isEmpty(), "这个模型上应当有可隐去的冗余盒（眼睛/眉毛等）");

        // 注意：这里**不能**再调用 isCoveredByOther —— 那是被测代码本身，
        // 用它验证它自己等于自证（第三轮审查指出过：把该函数改成恒 true，这条仍绿）。
        // 改为独立重算：把盒 i 的 8 个角点逐点问"是否落在某个**别的**同分区盒内"。
        for (int i : hidden) {
            double[][] corners = Compare.corners(rig, i);
            boolean covered = false;
            for (int j = 0; j < rig.boxCount() && !covered; j++) {
                if (j == i || rig.boxPart(j) != rig.boxPart(i)) {
                    continue;
                }
                boolean all = true;
                for (double[] c : corners) {
                    if (!rig.pointInsideBox(j, c[0], c[1], c[2], Compare.EPS)) {
                        all = false;
                        break;
                    }
                }
                covered = all;
            }
            assertTrue(covered,
                    rig.boxBoneName(i) + " 被隐去了，但独立重算显示它并未被同分区盒完全包含");
        }
    }

    @Test
    void aBoxThatIsOnlyPartiallyInsideAnotherMustStayVisible() {
        // 这是"误隐"最容易发生的情形：小盒**部分**伸进大盒，若过滤写成"有交集就藏"，它会被误隐，
        // 于是伸出那一段就打不到了——而模型自带的射线测试根本覆盖不到这种构造。
        RigTemplate nested = new RigTemplate("nested",
                List.of(new RigBone("Only", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(new RigBox(0, 0, 1, 0, 0.5, 0.5, 0.5, HitPart.BODY),
                        new RigBox(0, 0.9, 1, 0, 0.5, 0.5, 0.5, HitPart.BODY)),
                1, 1, 1);
        HitRig rig = new HitRigBuilder(nested).rebuild();
        boolean[] visible = new boolean[rig.boxCount()];
        for (int i : DiagFilter.visible(rig)) {
            visible[i] = true;
        }
        assertTrue(visible[0] && visible[1],
                "两个盒只是部分重叠，谁也没包住谁，必须都可见");
    }

    @Test
    void twoIdenticalBoxesDoNotHideEachOther() {
        // 两个完全相同的同分区盒若互相"包含"，会被双双隐去，visible 变成 0——
        // 那不是隐去冗余，是把整个形状藏了。要求"只有严格更大的盒才能隐去别人"。
        RigTemplate twin = new RigTemplate("twin",
                List.of(new RigBone("Only", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(new RigBox(0, 0, 1, 0, 0.5, 0.5, 0.5, HitPart.BODY),
                        new RigBox(0, 0, 1, 0, 0.5, 0.5, 0.5, HitPart.BODY)),
                1, 1, 1);
        HitRig rig = new HitRigBuilder(twin).rebuild();
        assertEquals(2, DiagFilter.visible(rig).length,
                "两个相同的盒必须都保留，不能互相隐掉");
    }

    @Test
    void hidingDoesNotChangeAnyHitResult() {
        // 核心保证：把被隐去的盒当成"不存在"，对一批射线的判定结果必须完全一致。
        HitRig full = rig();
        int[] visible = DiagFilter.visible(full);

        List<double[]> rays = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            double a = i * 0.137;
            rays.add(new double[]{Math.cos(a) * 0.9, 0.1 + (i % 20) * 0.1, Math.sin(a) * 0.9,
                    -Math.cos(a), 0.02, -Math.sin(a)});
        }

        for (double[] r : rays) {
            boolean hit = full.raycast(r[0], r[1], r[2], r[3], r[4], r[5], 12);
            HitPart part = hit ? full.hitPart() : null;

            // 只在"可见盒"集合里重算最近入射盒，分区必须与完整形状一致。
            int nearest = -1;
            double best = Double.MAX_VALUE;
            for (int i : visible) {
                double t = rayBox(full, i, r);
                if (t > 0 && t < best) {
                    best = t;
                    nearest = i;
                }
            }
            boolean hitVisible = nearest >= 0 && best < 12;
            assertEquals(hit, hitVisible,
                    "隐去冗余盒后判定结果变了，说明过滤不是无害的");
            if (hit) {
                assertEquals(part, full.boxPart(nearest),
                        "最近入射盒的分区必须一致：隐去的盒不能改变命中分区");
            }
        }
    }

    /** 射线与单盒求交，返回入射 t；未命中返回 -1。 */
    private static double rayBox(HitRig rig, int box, double[] r) {
        double[][] c = Compare.corners(rig, box);
        double[] min = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        double[] max = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double[] p : c) {
            for (int a = 0; a < 3; a++) {
                min[a] = Math.min(min[a], p[a]);
                max[a] = Math.max(max[a], p[a]);
            }
        }
        double tmin = 0;
        double tmax = Double.MAX_VALUE;
        for (int a = 0; a < 3; a++) {
            if (Math.abs(r[a + 3]) < 1e-9) {
                if (r[a] < min[a] || r[a] > max[a]) {
                    return -1;
                }
                continue;
            }
            double t1 = (min[a] - r[a]) / r[a + 3];
            double t2 = (max[a] - r[a]) / r[a + 3];
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) {
                return -1;
            }
        }
        return tmin;
    }
}
