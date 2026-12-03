package com.kinetic.playground.diag;

import com.kinetic.hitbox.HitRig;

import java.util.ArrayList;
import java.util.List;

/**
 * 形状与参照网格的差异：漏判点（网格有、形状无）与多判点（形状有、网格无）。
 *
 * <p>两条硬规则：
 * <ul>
 *   <li><b>必须带容差</b>：角点由旋转矩阵算出，反解回去有 1e-16 级误差，严格比较会在完全正确的
 *       形状上标出几十个假点。假阳性比不检查更糟——它会让人去修不存在的问题。</li>
 *   <li><b>参照必须来自独立路径</b>：这里只负责比较，参照网格怎么来的由调用方保证。
 *       若参照也是用被测那份公式生成的，结果永远是 0，等于没测。</li>
 * </ul>
 */
public final class Compare {

    /** 默认容差（格）。 */
    public static final double EPS = 1e-6;

    private Compare() {
    }

    public record Result(List<double[]> missed, List<double[]> extra) {
        public boolean clean() {
            return missed.isEmpty() && extra.isEmpty();
        }
    }

    public static Result of(HitRig shape, HitRig mesh, double tolerance) {
        List<double[]> missed = new ArrayList<>();
        for (int i = 0; i < mesh.boxCount(); i++) {
            for (double[] p : corners(mesh, i)) {
                if (!shape.contains(p[0], p[1], p[2], tolerance)) {
                    missed.add(p);
                }
            }
        }
        List<double[]> extra = new ArrayList<>();
        for (int i = 0; i < shape.boxCount(); i++) {
            for (double[] p : corners(shape, i)) {
                if (!mesh.contains(p[0], p[1], p[2], tolerance)) {
                    extra.add(p);
                }
            }
        }
        return new Result(missed, extra);
    }

    public static Result of(HitRig shape, HitRig mesh) {
        return of(shape, mesh, EPS);
    }

    public static double[][] corners(HitRig rig, int box) {
        double[][] out = new double[8][3];
        int i = 0;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    out[i++] = rig.boxCorner(box, sx, sy, sz);
                }
            }
        }
        return out;
    }
}
