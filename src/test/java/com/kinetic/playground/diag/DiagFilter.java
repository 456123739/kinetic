package com.kinetic.playground.diag;

import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;

import java.util.ArrayList;
import java.util.List;

/**
 * 显示过滤：只显示"外壳盒"，把被同分区盒完全包含的盒从**图上**隐去。
 *
 * <p>为什么可以这么做：若盒 A 的 8 个角点全部落在盒 B 内（凸体，角点在内即整体在内），
 * 且两者分区相同，那么任何射线若击中 A 必先击中 B，伤害结果与命中哪个盒无关——
 * A 对判定**没有任何影响**，只会在图上制造噪声（典型例子是瞳孔、眼睑、眉毛这些小方块，
 * 它们全在头部盒内，画出来只是一堆重叠的小方框）。
 *
 * <p>关键约束：**只影响显示，不影响形状**。{@code HitRig} 里仍然有全部盒，
 * 求交与伤害结算完全不变。这条由 {@code DiagFilterTest} 锁住。
 */
public final class DiagFilter {

    private DiagFilter() {
    }

    /** 返回应当显示的盒下标（未被任何同分区盒完全包含的那些）。 */
    public static int[] visible(HitRig rig) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < rig.boxCount(); i++) {
            if (!isCoveredByOther(rig, i)) {
                out.add(i);
            }
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    /** 该盒是否被另一个同分区的盒完全包含。 */
    public static boolean isCoveredByOther(HitRig rig, int index) {
        HitPart part = rig.boxPart(index);
        double[][] corners = Compare.corners(rig, index);
        double own = volume(rig, index);
        for (int j = 0; j < rig.boxCount(); j++) {
            if (j == index || rig.boxPart(j) != part) {
                continue;
            }
            // 只有**严格更大**的盒才有资格隐去别人。
            // 否则两个完全相同的盒会互相"包含"对方，双双被隐，visible 变成 0——
            // 那不是"隐去冗余"，是"把整个形状藏了"。
            if (volume(rig, j) <= own * (1 + 1e-9)) {
                continue;
            }
            boolean inside = true;
            for (double[] c : corners) {
                if (!containsBox(rig, j, c[0], c[1], c[2])) {
                    inside = false;
                    break;
                }
            }
            if (inside) {
                return true;
            }
        }
        return false;
    }

    /** 盒体积（用于"严格更大"判定）。 */
    private static double volume(HitRig rig, int box) {
        return 8 * rig.boxHalfX(box) * rig.boxHalfY(box) * rig.boxHalfZ(box);
    }

    /** 单盒包含判定（带容差），避免浮点压线导致的假"在外"。 */
    private static boolean containsBox(HitRig rig, int box, double x, double y, double z) {
        double[][] corners = Compare.corners(rig, box);
        double[] min = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        double[] max = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double[] c : corners) {
            for (int a = 0; a < 3; a++) {
                min[a] = Math.min(min[a], c[a]);
                max[a] = Math.max(max[a], c[a]);
            }
        }
        // 用轴对齐包围盒做保守判定：只有点确实落在盒的 AABB 内才继续；
        // 严格的盒内判定交给 HitRig（它知道朝向）。
        double eps = Compare.EPS;
        if (x < min[0] - eps || x > max[0] + eps
                || y < min[1] - eps || y > max[1] + eps
                || z < min[2] - eps || z > max[2] + eps) {
            return false;
        }
        return rigInside(rig, box, x, y, z);
    }

    private static boolean rigInside(HitRig rig, int box, double x, double y, double z) {
        // HitRig 只暴露"整体包含"，这里需要单盒：用射线从点向任意方向打，判断首个命中是否为该盒。
        // 更简单可靠的做法：把该盒的 8 个角点之外再取盒中心，用 contains 不行（会命中别的盒）。
        // 因此改用几何方式：盒的局部坐标 = 中心 + 三个半轴，点变换回局部即可。
        return rig.pointInsideBox(box, x, y, z, Compare.EPS);
    }
}
