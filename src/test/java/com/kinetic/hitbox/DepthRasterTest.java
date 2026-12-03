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
    }

    @Test
    void nearerQuadWinsWhenDrawnLast() {
        DepthRaster raster = new DepthRaster(100, 100);
        fill(raster, FAR, -5);
        fill(raster, NEAR, 5);
        assertEquals(NEAR.getRGB(), raster.colorAt(50, 50).getRGB());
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
        assertTrue(raster.paintedPixels() > 0);
    }
}
