package com.kinetic.playground.diag;

import java.util.ArrayList;
import java.util.List;

/**
 * 选出**朝向相机**的盒面，并返回这些面的边。
 *
 * <p>独立成公共类是为了可测：它原来是 `SolidFigure` 里的私有方法，测试只能另写一份"本地副本"
 * 去比对，等于自证——审查实测把实现改成面心后，全仓 992 个用例没有一个变红。
 *
 * <p>关键点：判断外法线必须用**盒心**（8 个角点的平均）。用面的中心会退化——
 * 面心与角点都在同一平面上，两者相减落在面内，与法线的点积恒为 0，方向就成了浮点噪声。
 */
public final class FaceSelect {

    /** 立方体 6 个面，索引按 {@link Compare#corners} 的约定（x 最慢、z 最快）。 */
    public static final int[][] FACES = {
            {0, 1, 3, 2}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 3, 7, 6},
            {0, 2, 6, 4}, {1, 3, 7, 5}};

    private FaceSelect() {
    }

    /** 面的外法线（单位向量）。 */
    public static double[] outwardNormal(double[][] corners, int[] face) {
        double[] boxCentre = centre(corners);
        double[] a = corners[face[0]];
        double[] b = corners[face[1]];
        double[] c = corners[face[2]];
        double[] n = normal(a, b, c);
        double[] outward = {a[0] - boxCentre[0], a[1] - boxCentre[1], a[2] - boxCentre[2]};
        if (n[0] * outward[0] + n[1] * outward[1] + n[2] * outward[2] < 0) {
            n = new double[]{-n[0], -n[1], -n[2]};
        }
        return n;
    }

    /** 该面是否朝向相机。 */
    public static boolean isFront(double[][] corners, int[] face, OrthoView view) {
        double[] n = outwardNormal(corners, face);
        double[] toViewer = view.toViewer();
        return n[0] * toViewer[0] + n[1] * toViewer[1] + n[2] * toViewer[2] > 0;
    }

    /** 朝向相机的面数。 */
    public static int frontFaceCount(double[][] corners, OrthoView view) {
        int count = 0;
        for (int[] face : FACES) {
            if (isFront(corners, face, view)) {
                count++;
            }
        }
        return count;
    }

    /** 朝向相机那些面的边（每条 6 个 double）。 */
    public static double[][] frontEdges(double[][] corners, OrthoView view) {
        List<double[]> out = new ArrayList<>();
        for (int[] face : FACES) {
            if (!isFront(corners, face, view)) {
                continue;
            }
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                out.add(new double[]{corners[face[i]][0], corners[face[i]][1], corners[face[i]][2],
                        corners[face[j]][0], corners[face[j]][1], corners[face[j]][2]});
            }
        }
        return out.toArray(new double[0][]);
    }

    private static double[] centre(double[][] corners) {
        double[] out = new double[3];
        for (double[] p : corners) {
            for (int k = 0; k < 3; k++) {
                out[k] += p[k] / corners.length;
            }
        }
        return out;
    }

    private static double[] normal(double[] a, double[] b, double[] c) {
        double ux = b[0] - a[0];
        double uy = b[1] - a[1];
        double uz = b[2] - a[2];
        double vx = c[0] - a[0];
        double vy = c[1] - a[1];
        double vz = c[2] - a[2];
        double nx = uy * vz - uz * vy;
        double ny = uz * vx - ux * vz;
        double nz = ux * vy - uy * vx;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        return len < 1e-12 ? new double[]{0, 0, 1}
                : new double[]{nx / len, ny / len, nz / len};
    }
}
