package com.kinetic.hitbox;

import com.kinetic.playground.diag.DepthRaster;
import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * z-buffer 的契约：深度大的（更近的）赢，且**与绘制顺序无关**。
 *
 * <p>这条性质正是画家算法做不到的：穿插几何不存在全局顺序。
 */
class DepthRasterTest {

    /*
     * 变异敏感度说明（不要以为四条都该抓同一个 bug）：
     * - nearerQuadWinsWhenDrawnFirst / depthTestIsNotLastWriteWins：抓"后写者赢"。
     * - nearerQuadWinsWhenDrawnLast：在两种实现下都正确（近的本来就最后画），
     *   它锁的是"正常顺序下必须对"，不是变异敏感项。
     * - partiallyOverlappingQuadsResolvePerPixel：锁逐像素归属，非重叠区与重叠区各归各的。
     * 实测把深度测试改成恒覆盖时，前两条红、后两条绿——这是预期，不是缺口。
     */

    private static final Color FAR = new Color(0x20, 0x20, 0xc0);
    private static final Color NEAR = new Color(0xc0, 0x20, 0x20);

    private static double[][] square() {
        return new double[][]{{10, 10}, {90, 10}, {90, 90}, {10, 90}};
    }

    private static void fill(DepthRaster raster, Color color, double depth) {
        double[][] s = square();
        raster.quad(s, new double[]{depth, depth, depth, depth}, color);
    }

    @Test
    void nearerQuadWinsWhenDrawnFirst() {
        DepthRaster raster = new DepthRaster(100, 100);
        fill(raster, NEAR, 5);
        fill(raster, FAR, -5);
        assertEquals(NEAR.getRGB(), raster.colorAt(50, 50).getRGB(),
                "先画近的、后画远的，近的仍必须赢——这是画家算法做不到的");
        // 断言深度缓冲本身，而不是只看颜色：颜色可能因两个类别恰好同色而蒙混过关。
        assertEquals(5.0, raster.depthAt(50, 50), 1e-6,
                "深度缓冲必须保留更近的深度值");
    }

    @Test
    void nearerQuadWinsWhenDrawnLast() {
        DepthRaster raster = new DepthRaster(100, 100);
        fill(raster, FAR, -5);
        fill(raster, NEAR, 5);
        assertEquals(NEAR.getRGB(), raster.colorAt(50, 50).getRGB());
        assertEquals(5.0, raster.depthAt(50, 50), 1e-6);
    }

    @Test
    void toleranceStaysWithinItsBoundsOnASteepSurface() {
        // 直接断言容差策略本身，不靠"画出多少像素"间接推断——
        // 前两版用例在平坦面/错误构造下都失效过（变异全绿）。
        // 造一个斜率 0.1/px 的陡面：局部梯度 0.1，若上限被放大就会超过 MAX_TOLERANCE。
        DepthRaster raster = new DepthRaster(100, 100);
        double[][] quad = {{0, 0}, {100, 0}, {100, 100}, {0, 100}};
        raster.quad(quad, new double[]{0, 10, 10, 0}, new Color(0x10, 0x10, 0x10));

        double tolerance = raster.toleranceAt(50, 50, 5e-3);
        assertTrue(tolerance >= 5e-3,
                "容差不能小于调用方给的基础值，实际 " + tolerance);
        assertTrue(tolerance <= DepthRaster.MAX_TOLERANCE + 1e-12,
                "容差不得超过上限 " + DepthRaster.MAX_TOLERANCE + "，实际 " + tolerance
                        + "——超过它线就会穿透面（审查实测 17.5%~30.2% 隐藏线泄漏）");

        // 平坦面上局部梯度为 0，容差应等于基础值。
        DepthRaster flat = new DepthRaster(100, 100);
        flat.quad(quad, new double[]{0, 0, 0, 0}, new Color(0x10, 0x10, 0x10));
        assertEquals(5e-3, flat.toleranceAt(50, 50, 5e-3), 1e-12,
                "平坦面上不该放大容差");
    }

    @Test
    void depthTestIsNotLastWriteWins() {
        // 直接对着"画家算法"的失效模式：先写远的，再写近的，然后**再写一次远的**。
        // 后写者赢的实现会让最后那次远的覆盖近的；z-buffer 不会。
        DepthRaster raster = new DepthRaster(100, 100);
        fill(raster, FAR, -5);
        fill(raster, NEAR, 5);
        fill(raster, FAR, -5);
        assertEquals(NEAR.getRGB(), raster.colorAt(50, 50).getRGB(),
                "最后一次写远处的面不该覆盖已写入的近处面");
        assertEquals(5.0, raster.depthAt(50, 50), 1e-6, "深度也不该被更远的值覆盖");
    }

    @Test
    void partiallyOverlappingQuadsResolvePerPixel() {
        // 两个四边形只重叠一半：重叠区必须是近的，非重叠区各归各的。
        DepthRaster raster = new DepthRaster(100, 100);
        raster.quad(new double[][]{{10, 10}, {90, 10}, {90, 90}, {10, 90}},
                new double[]{-5, -5, -5, -5}, FAR);
        raster.quad(new double[][]{{60, 60}, {140, 60}, {140, 140}, {60, 140}},
                new double[]{5, 5, 5, 5}, NEAR);

        assertEquals(FAR.getRGB(), raster.colorAt(30, 30).getRGB(), "非重叠区仍是远的");
        assertEquals(NEAR.getRGB(), raster.colorAt(80, 80).getRGB(), "重叠区必须是近的");
        assertEquals(-5.0, raster.depthAt(30, 30), 1e-6);
        assertEquals(5.0, raster.depthAt(80, 80), 1e-6);
        assertTrue(raster.paintedPixels() > 0);
    }
}
