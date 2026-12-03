package com.kinetic.playground.diag;

import java.awt.Color;
import java.awt.image.BufferedImage;

/**
 * 逐像素 z-buffer 光栅器：三角形填充 + 深度测试。
 *
 * <p>为什么必须用它替换画家算法：角色模型的盒**大量互相穿插**（衣袖套在手臂上、衣物压在本体上）。
 * 穿插的两块面之间不存在一个"谁先画谁后画"的全局顺序——画家算法在这种输入上没有正确解。
 * 实测在 2_steve 上，画家算法有 6.53% 的内部像素是"更远的面盖住更近的面"。
 *
 * <p>z-buffer 逐像素比较深度，与绘制顺序无关，因此对穿插几何也正确。
 *
 * <p>深度约定：**值越大越靠近观察者**（与 {@link OrthoView#depth} 一致），因此保留更大的值。
 */
public final class DepthRaster {

    private final int width;
    private final int height;
    private final double[] depth;
    private final int[] pixels;
    private int painted;
    /** 本格内观测到的最大深度梯度（深度/像素）。用于给线算自适应容差。 */
    private double maxSlope;

    public DepthRaster(int width, int height) {
        this.width = width;
        this.height = height;
        this.depth = new double[width * height];
        this.pixels = new int[width * height];
        java.util.Arrays.fill(depth, -Double.MAX_VALUE);
    }

    /** 已写入的像素数（用于"有没有画出来"的断言）。 */
    public int paintedPixels() {
        return painted;
    }

    /** 某个像素的深度；从未写入返回 -inf。 */
    public double depthAt(int x, int y) {
        return depth[y * width + x];
    }

    public Color colorAt(int x, int y) {
        int rgb = pixels[y * width + x];
        return new Color(rgb, true);
    }

    /**
     * 填充一个凸四边形（四个点按顺序给出，屏幕坐标 + 各自深度）。
     *
     * <p>拆成两个三角形。屏幕坐标用 double，避免整数量化让相邻面互相"骑"上去。
     */
    public void quad(double[][] screen, double[] depths, Color color) {
        triangle(screen[0], screen[1], screen[2], depths[0], depths[1], depths[2], color);
        triangle(screen[0], screen[2], screen[3], depths[0], depths[2], depths[3], color);
    }

    private void triangle(double[] a, double[] b, double[] c,
                          double da, double db, double dc, Color color) {
        double area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
        if (Math.abs(area) < 1e-9) {
            return;
        }
        int minX = (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0])));
        int maxX = (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0])));
        int minY = (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1])));
        int maxY = (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1])));
        minX = Math.max(0, minX);
        minY = Math.max(0, minY);
        maxX = Math.min(width - 1, maxX);
        maxY = Math.min(height - 1, maxY);

        noteSlope(da, db, dc, minX, maxX, minY, maxY);
        int rgb = color.getRGB();
        for (int y = minY; y <= maxY; y++) {
            double py = y + 0.5;
            for (int x = minX; x <= maxX; x++) {
                double px = x + 0.5;
                double w0 = ((b[0] - px) * (c[1] - py) - (b[1] - py) * (c[0] - px)) / area;
                double w1 = ((c[0] - px) * (a[1] - py) - (c[1] - py) * (a[0] - px)) / area;
                double w2 = 1 - w0 - w1;
                if (w0 < -1e-9 || w1 < -1e-9 || w2 < -1e-9) {
                    continue;
                }
                double z = w0 * da + w1 * db + w2 * dc;
                int index = y * width + x;
                // 更深（更靠近观察者）才覆盖；与绘制顺序无关，这正是它优于画家算法的地方。
                if (z > depth[index]) {
                    depth[index] = z;
                    pixels[index] = rgb;
                    painted++;
                }
            }
        }
    }

    /**
     * 画一条带深度测试的线段。
     *
     * <p>不做深度测试的话，被实体挡住的边也会画在最上面——图上就会出现大量"穿模线"，
     * 让人误以为盒之间有缝。线框必须和面用同一个深度缓冲。
     *
     * @param epsilon 允许的深度容差。必须略大于"半像素"造成的深度差：
     *                线用整数像素取整，而三角形在 (x+0.5, y+0.5) 处采样，两者最多差半个像素的深度。
     *                epsilon=1e-3 时斜面（深度斜率 0.005/px）上 180/181 个线像素会被自己的面剔掉；
     *                取 5e-3 才能全活。这个值不能凭感觉调，要按最陡的深度斜率算。
     */
    public void line(double x0, double y0, double z0, double x1, double y1, double z1,
                     Color color, double epsilon) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        int steps = (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)));
        if (steps <= 0) {
            steps = 1;
        }
        int rgb = color.getRGB();
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            int x = (int) Math.round(x0 + dx * t);
            int y = (int) Math.round(y0 + dy * t);
            if (x < 0 || y < 0 || x >= width || y >= height) {
                continue;
            }
            double z = z0 + (z1 - z0) * t;
            int index = y * width + x;
            // 容差覆盖"半像素采样误差"，但必须用**该像素附近的局部梯度**，并且有上限。
            // 曾经用"整格最大梯度"，1px 宽的 edge-on 面就能把全局值拉到 0.43，
            // 有效容差变成 0.21 格（固定的 43 倍），线直接穿过了面——
            // 实测 17.5%~30.2% 的隐藏线因此被画出来。宁可让陡面上的边稍有断续，
            // 也不能让线穿透：前者是"少画"，后者是"画错"。
            double effective = toleranceAt(x, y, epsilon);
            if (z + effective < depth[index]) {
                continue; // 被更近的面挡住
            }
            pixels[index] = rgb;
        }
    }

    /**
     * 该像素实际使用的深度容差。**公开给测试**：容差策略必须能被直接断言，
     * 靠"画出来多少像素"间接推断会因为场景构造不当而失效（本项目连续两版用例都是这样失效的）。
     */
    public double toleranceAt(int x, int y, double base) {
        return Math.max(base, Math.min(0.5 * localSlope(x, y) + 1e-5, MAX_TOLERANCE));
    }

    /**
     * 容差上界。取值有实测依据，不是拍的：
     *
     * <p>第九轮审查用独立 Python 参考渲染测了三档（hidden = 面深度 − 线深度 > 5e-3）：
     * <ul>
     *   <li>固定 5e-3：线框 0%、实体 0%（但陡面边会被剔成虚线）</li>
     *   <li>整格最大梯度：线框 19.3%、实体 30.2%（线穿透面）</li>
     *   <li>逐像素局部 + 上限 0.01：线框 0.955%、实体 <b>1.182%</b>（超 1% 门槛）</li>
     *   <li>逐像素局部 + 上限 <b>0.008</b>：线框 0.724%、实体 <b>0.835%</b>（均 ≤1%）</li>
     * </ul>
     * 因此取 0.008（1.6× 基础值）。代价是约 0.7% 的线像素在陡面上断续——比线穿透面可接受。
     *
     * <p>不要改成"朝观察者固定偏置 1px"：最陡面的斜率是 0.43 格/px，1px 偏置就是 0.43 格，
     * 会回到穿透面的老问题。若要用偏置，必须同时夹在 ≤0.008 格。
     */
    public static final double MAX_TOLERANCE = 0.008;

    /**
     * 该像素附近的局部深度梯度（深度/像素）。
     *
     * <p>用深度缓冲的邻居差分估计。邻域无深度（-inf）时返回 0。
     */
    private double localSlope(int x, int y) {
        if (x <= 0 || y <= 0 || x >= width - 1 || y >= height - 1) {
            return 0;
        }
        double c = depth[y * width + x];
        double x0 = depth[y * width + x - 1];
        double x1 = depth[y * width + x + 1];
        double y0 = depth[(y - 1) * width + x];
        double y1 = depth[(y + 1) * width + x];
        if (c == -Double.MAX_VALUE) {
            return 0;
        }
        double sx = (isSet(x0) && isSet(x1)) ? Math.abs(x1 - x0) / 2 : 0;
        double sy = (isSet(y0) && isSet(y1)) ? Math.abs(y1 - y0) / 2 : 0;
        return Math.max(sx, sy);
    }

    private boolean isSet(double v) {
        return v != -Double.MAX_VALUE;
    }

    /** 记录该三角形在屏幕上的最大深度变化率（仅用于诊断，不参与容差计算）。 */
    private void noteSlope(double da, double db, double dc, int minX, int maxX, int minY, int maxY) {
        double dMin = Math.min(da, Math.min(db, dc));
        double dMax = Math.max(da, Math.max(db, dc));
        int w = Math.max(1, maxX - minX);
        int h = Math.max(1, maxY - minY);
        maxSlope = Math.max(maxSlope, (dMax - dMin) / Math.max(1, Math.min(w, h)));
    }

    /** 只写深度、不写颜色（给"隐藏的深度填充"用）。 */
    public void depthQuad(double[][] screen, double[] depths) {
        depthTriangle(screen[0], screen[1], screen[2], depths[0], depths[1], depths[2]);
        depthTriangle(screen[0], screen[2], screen[3], depths[0], depths[2], depths[3]);
    }

    private void depthTriangle(double[] a, double[] b, double[] c,
                               double da, double db, double dc) {
        double area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
        if (Math.abs(area) < 1e-9) {
            return;
        }
        int minX = Math.max(0, (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0]))));
        int maxX = Math.min(width - 1, (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
        int minY = Math.max(0, (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1]))));
        int maxY = Math.min(height - 1, (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
        noteSlope(da, db, dc, minX, maxX, minY, maxY);
        for (int y = minY; y <= maxY; y++) {
            double py = y + 0.5;
            for (int x = minX; x <= maxX; x++) {
                double px = x + 0.5;
                double w0 = ((b[0] - px) * (c[1] - py) - (b[1] - py) * (c[0] - px)) / area;
                double w1 = ((c[0] - px) * (a[1] - py) - (c[1] - py) * (a[0] - px)) / area;
                double w2 = 1 - w0 - w1;
                if (w0 < -1e-9 || w1 < -1e-9 || w2 < -1e-9) {
                    continue;
                }
                double z = w0 * da + w1 * db + w2 * dc;
                int index = y * width + x;
                if (z > depth[index]) {
                    depth[index] = z;
                }
            }
        }
    }

    /** 画一个圆环（用 12 段折线近似）。用于"多余"标记，形状上区别于"缺失"的 ×。 */
    public void ring(double cx, double cy, double cz, double radius, Color color, double epsilon) {
        int segments = 12;
        for (int i = 0; i < segments; i++) {
            double a0 = 2 * Math.PI * i / segments;
            double a1 = 2 * Math.PI * (i + 1) / segments;
            line(cx + Math.cos(a0) * radius, cy + Math.sin(a0) * radius, cz,
                    cx + Math.cos(a1) * radius, cy + Math.sin(a1) * radius, cz, color, epsilon);
        }
    }

    /** 转成图像；从未写入的像素保持全透明。 */
    public BufferedImage toImage() {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, width, height, pixels, 0, width);
        return image;
    }
}
