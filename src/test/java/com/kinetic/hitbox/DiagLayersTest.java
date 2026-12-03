package com.kinetic.hitbox;

import com.kinetic.playground.diag.DiagCanvas;
import com.kinetic.playground.diag.OrthoView;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三个图层都必须"真的画出来"。
 *
 * <p>这三条锁的是**存在性**：删掉绘制循环、把深度容差调错、或者标记被深度剔除，
 * 画面上就什么都不剩。没有这类断言时，"线框消失"这种 bug 只能靠肉眼发现——
 * 而肉眼在密集线框里恰恰最不可靠。
 */
class DiagLayersTest {

    private static final int CELL = 200;
    private static final int HEADER = 26;

    private static double[][] box(double cx, double cy, double cz, double half) {
        double[][] out = new double[8][3];
        int i = 0;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    out[i++] = new double[]{cx + sx * half, cy + sy * half, cz + sz * half};
                }
            }
        }
        return out;
    }

    private static double[][] edges(double[][] c) {
        int[][] e = {{0, 1}, {1, 3}, {3, 2}, {2, 0}, {4, 5}, {5, 7}, {7, 6}, {6, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        double[][] out = new double[e.length][6];
        for (int i = 0; i < e.length; i++) {
            out[i] = new double[]{c[e[i][0]][0], c[e[i][0]][1], c[e[i][0]][2],
                    c[e[i][1]][0], c[e[i][1]][1], c[e[i][1]][2]};
        }
        return out;
    }

    private static int countWhite(BufferedImage image) {
        int count = 0;
        for (int y = HEADER; y < HEADER + CELL; y++) {
            for (int x = 0; x < CELL; x++) {
                Color c = new Color(image.getRGB(x, y));
                if (c.getRed() > 220 && c.getGreen() > 220 && c.getBlue() > 220) {
                    count++;
                }
            }
        }
        return count;
    }

    private static int countColour(BufferedImage image, Color target) {
        return countColour(image, target, 0.02f);
    }

    private static int countColour(BufferedImage image, Color target, float hueTolerance) {
        float[] t = Color.RGBtoHSB(target.getRed(), target.getGreen(), target.getBlue(), null);
        int count = 0;
        for (int y = HEADER; y < HEADER + CELL; y++) {
            for (int x = 0; x < CELL; x++) {
                Color c = new Color(image.getRGB(x, y));
                float[] h = Color.RGBtoHSB(c.getRed(), c.getGreen(), c.getBlue(), null);
                if (h[1] < 0.25f || h[2] < 0.2f) {
                    continue;
                }
                float d = Math.abs(h[0] - t[0]);
                d = Math.min(d, 1f - d);
                if (d < hueTolerance) {
                    count++;
                }
            }
        }
        return count;
    }

    @Test
    void wireframeLayerActuallyDraws() {
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvas = new DiagCanvas(1, 1, CELL, CELL, "line probe");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "lines").view(view);
        cell.shape(edges(box(0, 0, 0, 0.5)), "wireBone", 1.5f);

        BufferedImage image = canvas.render();
        int pixels = countColour(image, DiagCanvas.colorOf("wireBone"));
        assertTrue(pixels > 200,
                "线框必须真的画出来，实际只有 " + pixels + " 个像素——"
                        + "删掉绘制循环或深度容差调错都会导致这个结果");
    }

    @Test
    void extraMarkerIsARingNotACross() {
        // "多余"必须是 ○、"缺失"必须是 ×：形状表意，不能只靠颜色。
        // 曾经两者都用两条交叉线画，缩略图或色弱下无法区分。
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvasRing = new DiagCanvas(1, 1, CELL, CELL, "ring");
        canvasRing.cell(0, 0, "ring").view(view).extra(new double[]{0, 0, 0});
        DiagCanvas canvasCross = new DiagCanvas(1, 1, CELL, CELL, "cross");
        canvasCross.cell(0, 0, "cross").view(view).miss(new double[]{0, 0, 0});

        int ringPixels = countColour(canvasRing.render(), DiagCanvas.EXTRA);
        // × 是纯白，饱和度 0，会被 countColour 的"近灰=背景"过滤掉，必须单独数白像素。
        int crossPixels = countWhite(canvasCross.render());
        assertTrue(ringPixels > 10 && crossPixels > 5,
                "两种标记都要画出来：○ " + ringPixels + " 像素，× " + crossPixels + " 像素");
        // 圆环周长约 19px、十字约 12px；若两者相同则说明又画成了同一形状。
        assertTrue(ringPixels > crossPixels,
                "○ 的像素数应明显多于 ×（环 12 段 vs 两条线），实际 " + ringPixels + " vs " + crossPixels);
    }

    @Test
    void markersAreHiddenBehindSolidGeometry() {
        // 标记必须有深度测试：实体盒后面的标记不该显示。
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvas = new DiagCanvas(1, 1, CELL, CELL, "occluded marker");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "occluded").view(view);
        cell.solid(box(0, 0, 1, 0.5), "solidBox", view);
        cell.miss(new double[]{0, 0, -1});

        int white = 0;
        java.awt.image.BufferedImage image = canvas.render();
        for (int y = HEADER; y < HEADER + CELL; y++) {
            for (int x = 0; x < CELL; x++) {
                Color c = new Color(image.getRGB(x, y));
                if (c.getRed() > 220 && c.getGreen() > 220 && c.getBlue() > 220) {
                    white++;
                }
            }
        }
        assertTrue(white < 5,
                "实体盒后面的标记不该可见，实际 " + white + " 个白像素——深度测试没生效");
    }

    @Test
    void markerLayerActuallyDraws() {
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvas = new DiagCanvas(1, 1, CELL, CELL, "marker probe");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "marker").view(view);
        cell.miss(new double[]{0, 0, 0});

        BufferedImage image = canvas.render();
        int white = 0;
        for (int y = HEADER; y < HEADER + CELL; y++) {
            for (int x = 0; x < CELL; x++) {
                Color c = new Color(image.getRGB(x, y));
                if (c.getRed() > 220 && c.getGreen() > 220 && c.getBlue() > 220) {
                    white++;
                }
            }
        }
        assertTrue(white > 5,
                "漏判标记必须真的画出来，实际只有 " + white + " 个白像素——"
                        + "标记若被深度测试整个剔除就会是 0");
    }
}
