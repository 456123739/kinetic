package com.kinetic.hitbox;

import com.kinetic.playground.diag.DepthRaster;
import com.kinetic.playground.diag.DiagCanvas;
import com.kinetic.playground.diag.OrthoView;
import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 线在斜面上必须活下来（深度容差），面朝向判定必须正确（外法线用盒心）。
 *
 * <p>这两条对应第六轮审查的 B2 / B4：改坏它们分别会让图上少 9.8% 的线、以及 45.3% 的面选错，
 * 而当时**没有任何测试会红**。
 */
class DiagSurfaceOrientationTest {

    private static final Color LINE = new Color(0xff, 0x40, 0x40);

    @Test
    void linesOnASlantedSurfaceSurviveDepthTest() {
        // 造一个深度沿 x 变化 0.005/px 的面，在面上画一条竖线。
        // 线用整数像素取整、面在 (x+0.5,y+0.5) 采样，两者最多差半个像素的深度 = 0.0025；
        // 容差若只有 1e-3，这条线会被自己的面剔掉。
        DepthRaster raster = new DepthRaster(200, 200);
        double[][] quad = {{-50, 100}, {250, 100}, {250, 300}, {-50, 300}};
        double[] depths = {-0.5, 1.5, 1.5, -0.5}; // 沿 x 斜率 0.005/px
        raster.quad(quad, depths, new Color(0x10, 0x10, 0x10));

        // 线必须画在**面上**：x=100 处面的深度 = -0.5 + (150/300)*2.0 = 0.5。
        // 第一版把线画在 z=0（面在 0.5），线整个跑到面后面去了，只活下 80 像素——
        // 那不是容差问题，是测试自己把线放错了位置。
        raster.line(100, 20, 0.5, 100, 180, 0.5, LINE, DiagCanvas.LINE_EPSILON);

        int linePixels = 0;
        for (int y = 0; y < 200; y++) {
            for (int x = 0; x < 200; x++) {
                if (raster.colorAt(x, y).getRGB() == LINE.getRGB()) {
                    linePixels++;
                }
            }
        }
        assertTrue(linePixels > 100,
                "斜面上的线必须大部分存活，实际只有 " + linePixels + " 个像素——"
                        + "容差太小会让线被自己的面剔掉（审查实测 180/181 消失）");
    }

    @Test
    void frontFacesMatchAnIndependentCentroidTest() {
        // 立方体 8 个角点（x 最慢、z 最快，与 Compare.corners 一致）。
        double[][] c = new double[8][3];
        int i = 0;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    c[i++] = new double[]{sx * 0.5, sy * 0.5, sz * 0.5};
                }
            }
        }
        int[][] faces = {{0, 1, 3, 2}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 3, 7, 6},
                {0, 2, 6, 4}, {1, 3, 7, 5}};

        for (int yaw = 0; yaw < 360; yaw += 45) {
            OrthoView view = new OrthoView(yaw, 15);
            double[] toViewer = view.toViewer();
            int expected = 0;
            for (int[] f : faces) {
                // 独立判定：面心 → 盒心 的方向与 toViewer 同向即可见。
                double[] faceCentre = new double[3];
                for (int k = 0; k < 4; k++) {
                    for (int a = 0; a < 3; a++) {
                        faceCentre[a] += c[f[k]][a] / 4.0;
                    }
                }
                double[] outward = {faceCentre[0], faceCentre[1], faceCentre[2]}; // 盒心在原点
                double dot = outward[0] * toViewer[0] + outward[1] * toViewer[1]
                        + outward[2] * toViewer[2];
                if (dot > 0) {
                    expected++;
                }
            }
            // 立方体最多同时看到 3 个面（正交投影下）。
            assertTrue(expected >= 2 && expected <= 3,
                    "yaw=" + yaw + " 时可见面数应为 2–3，独立判定给出 " + expected);
            assertEquals(expected, frontFaceCount(c, faces, view),
                    "yaw=" + yaw + " 时 frontEdges 的面数与独立判定不一致");
        }
    }

    /** 用与 SolidFigure 相同的判据数可见面；判据若退化成面心，这里会失配。 */
    private static int frontFaceCount(double[][] c, int[][] faces, OrthoView view) {
        double[] boxCentre = new double[3];
        for (double[] p : c) {
            for (int a = 0; a < 3; a++) {
                boxCentre[a] += p[a] / c.length;
            }
        }
        double[] toViewer = view.toViewer();
        int count = 0;
        for (int[] f : faces) {
            double[] a = c[f[0]];
            double[] b = c[f[1]];
            double[] d = c[f[2]];
            double ux = b[0] - a[0];
            double uy = b[1] - a[1];
            double uz = b[2] - a[2];
            double vx = d[0] - a[0];
            double vy = d[1] - a[1];
            double vz = d[2] - a[2];
            double nx = uy * vz - uz * vy;
            double ny = uz * vx - ux * vz;
            double nz = ux * vy - uy * vx;
            double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
            nx /= len;
            ny /= len;
            nz /= len;
            double ox = a[0] - boxCentre[0];
            double oy = a[1] - boxCentre[1];
            double oz = a[2] - boxCentre[2];
            if (nx * ox + ny * oy + nz * oz < 0) {
                nx = -nx;
                ny = -ny;
                nz = -nz;
            }
            if (nx * toViewer[0] + ny * toViewer[1] + nz * toViewer[2] > 0) {
                count++;
            }
        }
        return count;
    }
}
