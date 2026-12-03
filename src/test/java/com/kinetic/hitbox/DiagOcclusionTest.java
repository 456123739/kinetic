package com.kinetic.hitbox;

import com.kinetic.playground.diag.DiagCanvas;
import com.kinetic.playground.diag.OrthoView;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 遮挡正确性必须由**像素**证明，不能靠"我看了觉得没问题"。
 *
 * <p>背景：画家排序曾把远近画反（`-depth` 应为 `depth`），而当时**没有任何测试能抓住**——
 * 只有肉眼在看图。这条用例把"近的盒必须盖住远的盒"变成可断言的像素事实。
 */
class DiagOcclusionTest {

    private static final double HALF = 0.5;

    /** 轴对齐盒的 8 个角点，索引与 DiagCanvas.solid 约定一致。 */
    private static double[][] corners(double cx, double cy, double cz) {
        double[][] out = new double[8][3];
        int i = 0;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    out[i++] = new double[]{cx + sx * HALF, cy + sy * HALF, cz + sz * HALF};
                }
            }
        }
        return out;
    }

    @Test
    void hiddenBoxContributesNoVisiblePixels() {
        // 像素级：两个同尺寸盒投影完全重合，正确遮挡下**远处盒一个可见像素都不该有**。
        // 上一版这里只断言绘制顺序，把"线框被无深度地重画一遍"这种 bug 放过去了
        // （审查实测：深度测试全去掉后该用例仍绿）。
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvas = new DiagCanvas(1, 1, 200, 200, "pixel probe");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "pixel").view(view);
        cell.solid(corners(0, 0, -1), "farBox", view);
        cell.solid(corners(0, 0, 1), "nearBox", view);

        java.awt.image.BufferedImage image = canvas.render();
        java.awt.Color near = DiagCanvas.mutedOf("nearBox");
        float nearHue = java.awt.Color.RGBtoHSB(near.getRed(), near.getGreen(), near.getBlue(), null)[0];

        int nearPixels = 0;
        int farPixels = 0;
        for (int y = 26; y < 226; y++) {
            for (int x = 0; x < 200; x++) {
                java.awt.Color c = new java.awt.Color(image.getRGB(x, y));
                float[] hsb = java.awt.Color.RGBtoHSB(c.getRed(), c.getGreen(), c.getBlue(), null);
                if (hsb[1] < 0.2f || hsb[2] < 0.15f) {
                    continue; // 背景
                }
                float d = Math.abs(hsb[0] - nearHue);
                d = Math.min(d, 1f - d);
                if (d < 0.03f) {
                    nearPixels++;
                } else {
                    farPixels++;
                }
            }
        }
        assertTrue(nearPixels > 1000, "近处盒必须占据大部分区域，实际 " + nearPixels);
        // 允许极少量泄漏：两个盒的轮廓边在栅格化时不可能逐像素完全重合，
        // 边界上会露出远处盒的一像素宽细线。实测 19 个（约占近处盒像素的 0.1%）。
        // 真正的遮挡错误（画家算法/线框重画）会给出成千上万个，两者量级差两个数量级。
        assertTrue(farPixels < 100,
                "远处盒被完全遮挡，可见像素应接近 0，实际 " + farPixels
                        + "（超过 100 说明深度测试没生效）");
    }

    @Test
    void fartherBoxIsDrawnFirst() {
        // 遮挡由"谁后画"决定，所以直接断言绘制顺序，而不是按像素猜颜色
        // （两个类别的色相可能很接近，按颜色分类会误判——本用例的第一版就是这么错的）。
        OrthoView view = new OrthoView(0, 0);
        DiagCanvas canvas = new DiagCanvas(1, 1, 200, 200, "order probe");
        DiagCanvas.Cell cell = canvas.cell(0, 0, "order").view(view);
        cell.solid(corners(0, 0, 1), "near", view);
        cell.solid(corners(0, 0, -1), "far", view);

        java.util.List<String> order = cell.drawOrder();
        int nearAt = order.indexOf("near");
        int farAt = order.indexOf("far");
        assertTrue(nearAt >= 0 && farAt >= 0, "两个盒都应当被绘制，实际顺序 " + order);
        assertTrue(farAt < nearAt,
                "远处盒必须先画、近处盒后画（画家算法），实际顺序 " + order
                        + "；顺序反了就是那个已修的 -depth bug 复现");

        // 顺带锁住 depth 的语义：z 大的离观察者更近。
        assertTrue(view.depth(0, 0, 1) > view.depth(0, 0, -1),
                "OrthoView.depth 必须是「越大越近」，否则排序方向无从判断");
    }
}
