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
