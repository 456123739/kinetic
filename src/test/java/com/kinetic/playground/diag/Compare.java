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

    /**
     * 体积采样：在两者的包围盒上打规则网格，统计"只有形状"与"只有网格"的格数。
     *
     * <p>为什么角点不够：两个相距 2 格的立方体，若被一个把它们连起来的并集盒覆盖，
     * 盒的 8 个角点全都落在某个立方体内（角点都在两端），{@link #of} 会报 0 漏判 0 多判，
     * 而中间那道 2 格宽的空气实际全是多判（实测 59.8%）。
     * 角点法只能查"顶点有没有被盖住"，查不出"体积有没有溢出"。
     *
     * @param resolution 每个轴上的采样数（总采样 = resolution³）
     */
    public static Volume volumes(HitRig shape, HitRig mesh, int resolution) {
        double minX = Math.min(shape.minX(), mesh.minX()) - 0.01;
        double maxX = Math.max(shape.maxX(), mesh.maxX()) + 0.01;
        double minY = Math.min(shape.minY(), mesh.minY()) - 0.01;
        double maxY = Math.max(shape.maxY(), mesh.maxY()) + 0.01;
        double minZ = Math.min(shape.minZ(), mesh.minZ()) - 0.01;
        double maxZ = Math.max(shape.maxZ(), mesh.maxZ()) + 0.01;
        int extra = 0;
        int missing = 0;
        int both = 0;
        for (int ix = 0; ix < resolution; ix++) {
            double x = minX + (maxX - minX) * (ix + 0.5) / resolution;
            for (int iy = 0; iy < resolution; iy++) {
                double y = minY + (maxY - minY) * (iy + 0.5) / resolution;
                for (int iz = 0; iz < resolution; iz++) {
                    double z = minZ + (maxZ - minZ) * (iz + 0.5) / resolution;
                    boolean inShape = shape.contains(x, y, z, EPS);
                    boolean inMesh = mesh.contains(x, y, z, EPS);
                    if (inShape && inMesh) {
                        both++;
                    } else if (inShape) {
                        extra++;
                    } else if (inMesh) {
                        missing++;
                    }
                }
            }
        }
        double cellX = (maxX - minX) / resolution;
        double cellY = (maxY - minY) / resolution;
        double cellZ = (maxZ - minZ) / resolution;
        return new Volume(extra, missing, both, Math.max(cellX, Math.max(cellY, cellZ)));
    }

    /**
     * 采样结果。
     *
     * <p><b>必须看 {@link #cellSize}。</b>规则网格采样的分辨率上限就是单元格边长：
     * 比它薄的特征（薄板、小凸起）可能整格漏掉，报出误导性的 0。
     * 0.01 格厚的薄板在 2 格模型、res=64 下（cell≈0.03）就是这种情况。
     * 需要更细的特征时，要么提高 resolution，要么用剖切图逐像素看。
     */
    public record Volume(int extra, int missing, int both, double cellSize) {
        public double extraRatio() {
            int shapeCells = extra + both;
            return shapeCells == 0 ? 0 : (double) extra / shapeCells;
        }

        public double missingRatio() {
            int meshCells = missing + both;
            return meshCells == 0 ? 0 : (double) missing / meshCells;
        }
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
