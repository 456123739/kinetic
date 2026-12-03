package com.kinetic.hitbox;

import com.kinetic.playground.diag.DiagCanvas;
import com.kinetic.playground.diag.OrthoView;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 取景必须按三维包围盒算，否则内容会被裁掉。
 *
 * <p>曾经的 bug：包围盒循环步长写成 2（把 z 恒当 0），于是 z 跨度大的姿态（俯卧）内容被裁。
 * 这条用例用一个立方体检验"屏幕上应当占多大、是否居中"，覆盖取景的两个方面。
 */
class DiagFramingTest {

    @Test
    void cubeIsCentredAndUsesTheExpectedArea() {
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvas = new DiagCanvas(1, 1, 200, 200, "framing probe");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "cube").view(view);

        // 1×1×1 的立方体，六个面。
        double[][] corners = new double[8][3];
        int i = 0;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    corners[i++] = new double[]{sx * 0.5, sy * 0.5 + 1, sz * 0.5};
                }
            }
        }
        cell.solid(corners, "cube", view);

        BufferedImage image = canvas.render();
        int headerH = 26;
        int minX = image.getWidth();
        int maxX = -1;
        int minY = image.getHeight();
        int maxY = -1;
        Color bg = DiagCanvas.CELL_BACKGROUND;
        // 从标题行下方开始扫：标题文字不是背景色，会干扰包围盒（第一版就是这么偏到 89 的）。
        for (int y = headerH + 22; y < headerH + 200; y++) {
            for (int x = 0; x < 200; x++) {
                Color c = new Color(image.getRGB(x, y));
                if (!near(c, bg) && !near(c, DiagCanvas.BACKGROUND)) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        assertTrue(maxX > minX, "立方体必须被画出来");
        int width = maxX - minX + 1;
        // 单元 200px、留白 16px → 可用 168px；单个立方体应当接近撑满（不允许只有一半）。
        assertTrue(width > 140, "立方体宽度只有 " + width + "px，说明取景只用了两个分量（旧 bug）");

        int centreX = (minX + maxX) / 2;
        assertTrue(Math.abs(centreX - 100) <= 8,
                "应当水平居中，实际中心 " + centreX + "（旧 bug 会整体偏左上）");
    }

    private static boolean near(Color a, Color b) {
        return Math.abs(a.getRed() - b.getRed()) <= 2
                && Math.abs(a.getGreen() - b.getGreen()) <= 2
                && Math.abs(a.getBlue() - b.getBlue()) <= 2;
    }
}
