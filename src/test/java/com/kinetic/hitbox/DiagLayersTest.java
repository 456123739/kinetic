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
    void depthOnlyPassHidesMarkersBehindIt() {
        // 锁住 Cell.depthOnly + DepthRaster.depthQuad：没有它，深度缓冲全 -inf，
        // 标记的深度测试就是空操作。审查实测删掉 DiagnosticFigure 里的 depthOnly 循环后
        // 隐藏边泄漏 100%、992 个用例无一变红。
        OrthoView view = new OrthoView(0, 0);
        double[][] box = box(0, 0, 1, 0.5);

        DiagCanvas without = new DiagCanvas(1, 1, CELL, CELL, "no depth");
        without.cell(0, 0, "no depth").view(view).miss(new double[]{0, 0, -1});
        assertTrue(countWhite(without.render()) > 5,
                "没有深度填充时，标记应当可见（这是对照，证明后面的断言有意义）");

        DiagCanvas with = new DiagCanvas(1, 1, CELL, CELL, "with depth");
        DiagCanvas.Cell cell = with.cell(0, 0, "with depth").view(view);
        cell.depthOnly(faces(box), view);
        cell.miss(new double[]{0, 0, -1});
        assertTrue(countWhite(with.render()) < 5,
                "有了深度填充，盒后面的标记必须被遮住");
    }

    /** 一个盒的 6 个面（每面 12 个 double）。 */
    private static double[][] faces(double[][] c) {
        int[][] quads = {{0, 1, 3, 2}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 3, 7, 6},
                {0, 2, 6, 4}, {1, 3, 7, 5}};
        double[][] out = new double[6][12];
        for (int i = 0; i < 6; i++) {
            for (int k = 0; k < 4; k++) {
                System.arraycopy(c[quads[i][k]], 0, out[i], k * 3, 3);
            }
        }
        return out;
    }

    @Test
    void wireframeBehindASolidBoxIsNotDrawn() {
        // 这条专门抓"线框被 Graphics2D 无深度重画一遍"（历史 62.6% 隐藏边泄漏的那个 bug）。
        // 做法：实体盒在前、线框盒在后，两者屏幕投影完全重合。
        // 正确实现下，线框被实体完全挡住 → 线色像素接近 0；
        // 若线被无深度地重画，12 条边会全部出现 → 上千像素。
        // 注意不能只断言"线像素 > 0"（wireframeLayerActuallyDraws 就是那样），
        // 隐藏边画回来只会让像素更多，永远抓不到。
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvas = new DiagCanvas(1, 1, CELL, CELL, "hidden wire");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "hidden wire").view(view);
        cell.solid(box(0, 0, 1, 0.5), "frontSolid", view);
        // 线框盒要比实体盒**小一圈**：同尺寸时两者轮廓重合，栅格化边界会留下约 1px 的缝，
        // 让少量线像素从缝里透出来（实测 285 个），无法区分"正常边界"与"整层重画"。
        cell.shape(edges(box(0, 0, -1, 0.3)), "hiddenWire", 1.5f);

        int linePixels = countColour(canvas.render(), DiagCanvas.colorOf("hiddenWire"));
        assertTrue(linePixels < 40,
                "实体盒后面的线框必须被遮住，实际画出 " + linePixels + " 个线色像素——"
                        + "线很可能被无深度地重画了一遍");
    }

    @Test
    void lineEpsilonNeverGrowsLargeEnoughToLeakThroughSurfaces() {
        // 容差是"半像素采样误差"的补偿，不能变成"让线穿过面"的通行证。
        // 曾经用整格最大梯度，1px 宽的 edge-on 面把有效容差拉到 0.21 格（固定的 43 倍），
        // 实测 17.5%~30.2% 的隐藏线被画出来。这里锁住上限。
        OrthoView view = new OrthoView(0, 0);
        double[][] big = box(0, 0, 1, 0.5);
        double[][] small = box(0, 0, -1, 0.3);

        // 造一个"陡峭面"：把后面的小盒压扁，制造很大的深度梯度。
        for (double[] p : small) {
            p[1] = p[1] * 0.02;
        }
        DiagCanvas canvas = new DiagCanvas(1, 1, CELL, CELL, "epsilon cap");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "epsilon cap").view(view);
        cell.depthOnly(faces(small), view);
        cell.solid(big, "frontSolid", view);
        cell.shape(edges(small), "hiddenWire", 1.5f);

        int linePixels = countColour(canvas.render(), DiagCanvas.colorOf("hiddenWire"));
        assertTrue(linePixels < 60,
                "陡峭面也不能让隐藏线透出来，实际 " + linePixels + " 个线色像素——"
                        + "容差上限被放大到了能穿透面的程度");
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
