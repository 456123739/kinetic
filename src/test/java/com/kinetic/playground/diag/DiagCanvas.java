package com.kinetic.playground.diag;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 诊断画布：多视角、多图层、带统计的审查图。
 *
 * <h2>不写进约定的规则（踩过的坑）</h2>
 * <ol>
 *   <li><b>默认线框，不填充。</b>填充会盖住内部结构，也会把"盒之间有缝"这种最该看见的信息糊掉。
 *       只有需要表达"覆盖体积"时才用半透明填充，且透明度固定 0.25，保证下层仍可见。</li>
 *   <li><b>逐像素深度。</b>实体面与线都走同一个 z-buffer（{@link DepthRaster}），
 *       与绘制顺序无关。画家算法在穿插盒上没有正确解——实测曾有 6.53% 的内部像素被更远的面盖住。
 *       线**绝不能**再用 Graphics2D 无深度地重画一遍，那会把隐藏边画回最上层。</li>
 *   <li><b>颜色只分类，不表意。</b>见 {@link Palette}。</li>
 *   <li><b>标记只用形状。</b>× = 缺失（网格有、形状无），○ = 多余（形状有、网格无）。</li>
 *   <li><b>重合判定必须带容差。</b>盒角点由旋转矩阵算出，反解回去有 1e-16 级误差，
 *       严格比较会在完全正确的形状上标出几十个假标记。</li>
 *   <li><b>每格必须带数字。</b>图要能自证：把计数印在格子里，避免"看起来没问题"就当没问题。</li>
 *   <li><b>视角不少于 4 个，推荐 8+1。</b>单视角只能看到一半，背面的错位完全不可见。</li>
 * </ol>
 */
public final class DiagCanvas {

    public static final Color BACKGROUND = new Color(0x0e, 0x10, 0x14);
    public static final Color CELL_BACKGROUND = new Color(0x16, 0x1a, 0x20);
    public static final Color MESH = new Color(0x6a, 0x76, 0x88);
    public static final Color TEXT = new Color(0xb8, 0xc4, 0xd4);
    public static final Color MUTED = new Color(0x8a, 0x94, 0xa6);
    public static final Color MISS = new Color(0xff, 0xff, 0xff);
    public static final Color EXTRA = new Color(0xff, 0xd0, 0x40);

    /** 线深度容差：见 DepthRaster#line 的说明（半像素深度差的量级）。测试要用同一个常量。 */
    public static final double LINE_EPSILON = 5e-3;

    private static final Font TITLE = new Font("SansSerif", Font.PLAIN, 11);
    private static final Font SMALL = new Font("SansSerif", Font.PLAIN, 9);

    private final int cols;
    private final int rows;
    private final int cellW;
    private final int cellH;
    private final int headerH;
    private final String caption;
    private final List<Cell> cells = new ArrayList<>();

    public DiagCanvas(int cols, int rows, int cellW, int cellH, String caption) {
        this.cols = cols;
        this.rows = rows;
        this.cellW = cellW;
        this.cellH = cellH;
        this.headerH = 26;
        this.caption = caption;
    }

    public Cell cell(int col, int row, String title) {
        Cell cell = new Cell(col, row, title);
        cells.add(cell);
        return cell;
    }

    private final List<String> legend = new ArrayList<>();

    /** 追加图例项（骨骼名）。没有图例的配色图等于不可反查——看到某个盒偏了却叫不出名字。 */
    public DiagCanvas legend(String key) {
        if (!legend.contains(key)) {
            legend.add(key);
        }
        return this;
    }

    private int legendHeight() {
        if (legend.isEmpty()) {
            return 0;
        }
        int perRow = Math.max(1, (cols * cellW - 24) / 150);
        int rows = (legend.size() + perRow - 1) / perRow;
        return 14 + rows * 14;
    }

    private void drawLegend(Graphics2D g, int top) {
        if (legend.isEmpty()) {
            return;
        }
        int perRow = Math.max(1, (cols * cellW - 24) / 150);
        g.setFont(SMALL);
        for (int i = 0; i < legend.size(); i++) {
            int col = i % perRow;
            int row = i / perRow;
            int x = 12 + col * 150;
            int y = top + 12 + row * 14;
            g.setColor(COLORS.of(legend.get(i)));
            g.fillRect(x, y - 7, 8, 8);
            g.setColor(TEXT);
            g.drawString(legend.get(i), x + 12, y);
        }
    }

    public void write(String path) {
        BufferedImage image = render();
        File file = new File(path);
        file.getParentFile().mkdirs();
        try {
            javax.imageio.ImageIO.write(image, "png", file);
        } catch (Exception e) {
            throw new IllegalStateException("cannot write " + path, e);
        }
        System.out.println("wrote " + file.getAbsolutePath());
    }

    /** 渲染到内存图像（测试要按像素断言，不能只写文件）。 */
    public BufferedImage render() {
        BufferedImage image = new BufferedImage(cols * cellW, rows * cellH + headerH + legendHeight(),
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(BACKGROUND);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setFont(SMALL);
        g.setColor(TEXT);
        g.drawString(caption, 10, 16);
        for (Cell cell : cells) {
            cell.draw(g, cellW, cellH, headerH);
        }
        drawLegend(g, headerH + rows * cellH);
        g.dispose();
        return image;
    }

    /** 取某个类别的填充色（测试用它判断"这一像素是谁画的"）。 */
    public static Color mutedOf(String category) {
        return COLORS.muted(category);
    }

    /** 取某个类别的线框色（亮档）。 */
    public static Color colorOf(String category) {
        return COLORS.bright(category);
    }

    /** 一格：一组图层 + 统计文字。 */
    public static final class Cell {

        private final int col;
        private final int row;
        private final String title;
        private final List<Segment> segments = new ArrayList<>();
        private final List<double[]> missPoints = new ArrayList<>();
        private final List<double[]> extraPoints = new ArrayList<>();
        private OrthoView view = new OrthoView(0, 15);
        private String stats = "";

        Cell(int col, int row, String title) {
            this.col = col;
            this.row = row;
            this.title = title;
        }

        public Cell view(OrthoView view) {
            this.view = view;
            return this;
        }

        public Cell stats(String stats) {
            this.stats = stats;
            return this;
        }

        /** 网格线框：细、灰、无填充。 */
        public Cell mesh(double[][] edges) {
            for (double[] e : edges) {
                segments.add(new Segment(e, MESH, 0.7f, 0.0));
            }
            return this;
        }

        /** 形状线框：按类别着色，比网格粗一点，保证在网格之上可辨。 */
        public Cell shape(double[][] edges, String category) {
            return shape(edges, category, 1.2f);
        }

        public Cell shape(double[][] edges, String category, float width) {
            Color color = COLORS.of(category);
            for (double[] e : edges) {
                segments.add(new Segment(e, color, width, 0.0));
            }
            return this;
        }

        /**
         * 只写深度、不写颜色的一遍。
         *
         * <p>线框图没有实体面，深度缓冲全是 -inf，标记就永远不会被遮挡——标记的深度测试在那种图上
         * 是空操作。加上这一遍隐藏的深度填充，标记才能正确地被身体挡住。
         */
        public Cell depthOnly(double[][] edgesFaces, OrthoView view) {
            for (double[] quad : edgesFaces) {
                Segment segment = new Segment(quad, new Color(0, 0, 0, 0), 0f, 1.0);
                segment.depthOnly = true;
                segments.add(segment);
            }
            return this;
        }

        /** 只画外表面的实体面：调用方已剔除内壁，这里只做背面剔除与明暗。 */
        public Cell solidFace(double[] quad, double[] normal, String category, OrthoView view) {
            double[] toViewer = view.toViewer();
            if (normal[0] * toViewer[0] + normal[1] * toViewer[1] + normal[2] * toViewer[2] <= 0) {
                return this;
            }
            double light = Math.abs(normal[0] * 0.35 + normal[1] * 0.80 + normal[2] * 0.48);
            double shade = 0.55 + 0.45 * Math.min(1.0, light);
            Color base = COLORS.muted(category);
            Color shaded = new Color(
                    clamp(base.getRed() * shade), clamp(base.getGreen() * shade),
                    clamp(base.getBlue() * shade));
            Segment segment = new Segment(quad, shaded, 0f, 1.0);
            segment.category = category;
            segments.add(segment);
            return this;
        }

        /** 轮廓：同色相但调到最亮，压在暗填充上，既不丢部位身份又能一眼分出边界。 */
        public Cell outline(double[][] edges, String category, float width) {
            Color color = COLORS.bright(category);
            for (double[] e : edges) {
                segments.add(new Segment(e, color, width, 0.0));
            }
            return this;
        }

        /** 半透明填充：只有确实需要表达覆盖体时才用，透明度固定 0.25。 */
        public Cell fill(double[][] quads, String category) {
            Color base = COLORS.of(category);
            Color color = new Color(base.getRed(), base.getGreen(), base.getBlue(), 64);
            for (double[] q : quads) {
                segments.add(new Segment(q, color, 0f, 1.0));
            }
            return this;
        }

        /**
         * 实体渲染一个盒：6 个面，背面剔除 + 按面朝向做明暗 + 画家算法。
         *
         * <p>为什么需要实体版：纯线框会把背面的线画在前面，造成"透视"错觉，
         * 也无法回答"这块体积有没有被盖住"。实体版回答覆盖问题，线框版回答结构问题，两者互补。
         *
         * @param corners 8 个角点，索引按 (sx,sy,sz) 的位序：0=(-,-,-) 1=(+,-,-) 2=(-,+,-) 3=(+,+,-)
         *                4=(-,-,+) 5=(+,-,+) 6=(-,+,+) 7=(+,+,+)
         */
        public Cell solid(double[][] corners, String category, OrthoView view) {
            // "model" 是保留名：中性灰，不与任何分类色竞争。实体图用它当底，
            // 让受击箱的白色轮廓成为唯一的高对比元素。
            Color base = COLORS.muted(category);
            double[] center = new double[3];
            for (double[] c : corners) {
                for (int a = 0; a < 3; a++) {
                    center[a] += c[a] / 8.0;
                }
            }
            int[][] faces = {
                    {0, 1, 3, 2}, {4, 5, 7, 6},   // -z, +z
                    {0, 1, 5, 4}, {2, 3, 7, 6},   // -y, +y
                    {0, 2, 6, 4}, {1, 3, 7, 5}};  // -x, +x
            for (int[] f : faces) {
                double[] a = corners[f[0]];
                double[] b = corners[f[1]];
                double[] c = corners[f[2]];
                double[] n = normal(a, b, c);
                double[] outward = {a[0] - center[0], a[1] - center[1], a[2] - center[2]};
                if (n[0] * outward[0] + n[1] * outward[1] + n[2] * outward[2] < 0) {
                    n = new double[]{-n[0], -n[1], -n[2]};
                }
                // 背面剔除：法线与"指向观察者"的方向同向才可见。
                double[] toViewer = view.toViewer();
                if (n[0] * toViewer[0] + n[1] * toViewer[1] + n[2] * toViewer[2] <= 0) {
                    continue;
                }
                double light = Math.abs(n[0] * 0.35 + n[1] * 0.80 + n[2] * 0.48);
                double shade = 0.42 + 0.58 * Math.min(1.0, light);
                Color shaded = new Color(
                        clamp(base.getRed() * shade), clamp(base.getGreen() * shade),
                        clamp(base.getBlue() * shade));
                double[] quad = new double[12];
                for (int i = 0; i < 4; i++) {
                    System.arraycopy(corners[f[i]], 0, quad, i * 3, 3);
                }
                Segment segment = new Segment(quad, shaded, 0f, 1.0);
                segment.category = category;
                segments.add(segment);
            }
            return this;
        }

        public Cell miss(double[] point) {
            missPoints.add(point);
            return this;
        }

        public Cell extra(double[] point) {
            extraPoints.add(point);
            return this;
        }

        /**
         * 按实际绘制顺序返回各类别序列（远的在前、近的在后）。
         *
         * <p>给测试用：遮挡正确性是"谁后画"决定的，直接断言顺序比按像素猜颜色可靠——
         * 两个类别的色相可能很接近，按颜色分类会误判（本项目的测试自己就踩过）。
         */
        public java.util.List<String> drawOrder() {
            java.util.List<Segment> copy = new ArrayList<>(segments);
            copy.sort(Comparator.comparingDouble(s -> s.depth(view)));
            java.util.List<String> out = new ArrayList<>();
            for (Segment s : copy) {
                if (!s.category.isEmpty()) {
                    out.add(s.category);
                }
            }
            return out;
        }

        void draw(Graphics2D g, int cellW, int cellH, int headerH) {
            int ox = col * cellW;
            int oy = headerH + row * cellH;
            g.setColor(CELL_BACKGROUND);
            g.fillRect(ox + 3, oy + 3, cellW - 6, cellH - 6);
            g.setFont(TITLE);
            g.setColor(TEXT);
            g.drawString(title, ox + 8, oy + 15);

            double minU = Double.MAX_VALUE;
            double maxU = -Double.MAX_VALUE;
            double minV = Double.MAX_VALUE;
            double maxV = -Double.MAX_VALUE;
            for (Segment s : segments) {
                // 步长必须是 3（x,y,z 三元组）。曾经写成 2 并把 z 恒传 0：
                // 于是取景只按 x,y 算、z 被当成 0，俯卧这类 z 跨度大的姿态会被裁掉左右两端。
                for (int i = 0; i + 2 < s.points.length; i += 3) {
                    double[] q = view.project(s.points[i], s.points[i + 1], s.points[i + 2]);
                    minU = Math.min(minU, q[0]);
                    maxU = Math.max(maxU, q[0]);
                    minV = Math.min(minV, q[1]);
                    maxV = Math.max(maxV, q[1]);
                }
            }
            // 标记也必须进包围盒：只算线段的话，一个只有标记的格子会因为 minU > maxU 提前返回，
            // 标记就永远画不出来（这是 DiagLayersTest 抓到的）。
            for (double[] p : missPoints) {
                double[] q = view.project(p[0], p[1], p[2]);
                minU = Math.min(minU, q[0]);
                maxU = Math.max(maxU, q[0]);
                minV = Math.min(minV, q[1]);
                maxV = Math.max(maxV, q[1]);
            }
            for (double[] p : extraPoints) {
                double[] q = view.project(p[0], p[1], p[2]);
                minU = Math.min(minU, q[0]);
                maxU = Math.max(maxU, q[0]);
                minV = Math.min(minV, q[1]);
                maxV = Math.max(maxV, q[1]);
            }
            if (minU > maxU) {
                return;
            }
            double span = Math.max(maxU - minU, maxV - minV);
            double pad = 16;
            double scale = Math.min((cellW - 2 * pad) / Math.max(span, 1e-6),
                    (cellH - 2 * pad - 26) / Math.max(span, 1e-6));
            double cx = (minU + maxU) / 2;
            double cy = (minV + maxV) / 2;
            double originX = ox + cellW / 2.0;
            double originY = oy + cellH / 2.0 + 6;

            // ── 实体面：逐像素 z-buffer，**不排序**。
            // 画家算法在穿插盒上没有正确解（实测 6.53% 内部像素被更远的面盖住），
            // z-buffer 与绘制顺序无关，这里先把它单独光栅化再贴上来。
            DepthRaster raster = new DepthRaster(cellW, cellH);
            for (Segment s : segments) {
                if (!s.quad) {
                    continue;
                }
                int n = s.points.length / 3;
                double[][] screen = new double[n][2];
                double[] depths = new double[n];
                for (int i = 0; i < n; i++) {
                    double wx = s.points[i * 3];
                    double wy = s.points[i * 3 + 1];
                    double wz = s.points[i * 3 + 2];
                    double[] q = view.project(wx, wy, wz);
                    screen[i] = new double[]{
                            cellW / 2.0 + (q[0] - cx) * scale,
                            cellH / 2.0 + 6 - (q[1] - cy) * scale};
                    depths[i] = view.depth(wx, wy, wz);
                }
                if (s.depthOnly) {
                    raster.depthQuad(screen, depths);
                } else {
                    raster.quad(screen, depths, s.color);
                }
            }
            // 线框也走同一个深度缓冲：否则被挡住的边会画在最上面，成为"穿模线"。
            for (Segment s : segments) {
                if (s.quad || s.width <= 0) {
                    continue;
                }
                for (int i = 0; i + 5 < s.points.length; i += 6) {
                    double ax = s.points[i];
                    double ay = s.points[i + 1];
                    double az = s.points[i + 2];
                    double bx = s.points[i + 3];
                    double by = s.points[i + 4];
                    double bz = s.points[i + 5];
                    double[] pa = view.project(ax, ay, az);
                    double[] pb = view.project(bx, by, bz);
                    raster.line(cellW / 2.0 + (pa[0] - cx) * scale,
                            cellH / 2.0 + 6 - (pa[1] - cy) * scale, view.depth(ax, ay, az),
                            cellW / 2.0 + (pb[0] - cx) * scale,
                            cellH / 2.0 + 6 - (pb[1] - cy) * scale, view.depth(bx, by, bz),
                            s.color, LINE_EPSILON);
                }
            }
            g.drawImage(raster.toImage(), ox, oy, null);

            // 注意：线**不再用 Graphics2D 重画**。
            // 曾经这里还有一遍"对所有非 quad 线段 g.drawLine"的循环，它绕过了深度缓冲，
            // 把已经被 z-buffer 剔除的隐藏边又原样画回最上层——实测 62.6% 的隐藏边因此可见，
            // 那是"线框在骗眼睛"的直接来源。线只走上面的 raster.line。

            // 标记也走同一个深度缓冲：背面的漏判点若画在最前面，会被读成"这里打不到"，
            // 而它其实被身体挡住了——那是另一种"图骗人"。
            for (double[] p : extraPoints) {
                double[] q = view.project(p[0], p[1], p[2]);
                double px = cellW / 2.0 + (q[0] - cx) * scale;
                double py = cellH / 2.0 + 6 - (q[1] - cy) * scale;
                double pz = view.depth(p[0], p[1], p[2]);
                // ○ 必须真的是**圆环**：曾经图省事用两条交叉线画，结果和漏判的 × 同形，
                // 只剩颜色不同——那就违反了"颜色只分类、形状表意"的规矩，色弱或缩略图下无法区分。
                raster.ring(px, py, pz, 3.0, EXTRA, LINE_EPSILON);
            }
            for (double[] p : missPoints) {
                double[] q = view.project(p[0], p[1], p[2]);
                double px = cellW / 2.0 + (q[0] - cx) * scale;
                double py = cellH / 2.0 + 6 - (q[1] - cy) * scale;
                double pz = view.depth(p[0], p[1], p[2]);
                raster.line(px - 3, py - 3, pz, px + 3, py + 3, pz, MISS, LINE_EPSILON);
                raster.line(px - 3, py + 3, pz, px + 3, py - 3, pz, MISS, LINE_EPSILON);
            }
            // 重新贴一次：标记是画在 raster 上的，必须再 blit 才能显示
            g.drawImage(raster.toImage(), ox, oy, null);

            g.setFont(SMALL);
            g.setColor(MUTED);
            g.drawString(stats, ox + 8, oy + cellH - 8);
        }
    }

    private static final Palette COLORS = new Palette();

    private static int clamp(double v) {
        return (int) Math.max(0, Math.min(255, Math.round(v)));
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

    /** 一条线段（6 个 float）或一个四边形（12 个 float）。 */
    private static final class Segment {
        final double[] points;
        final Color color;
        final float width;
        final boolean quad;
        String category = "";
        boolean depthOnly;

        Segment(double[] points, Color color, float width, double quadFlag) {
            this.points = points;
            this.color = color;
            this.width = width;
            this.quad = quadFlag > 0.5;
        }

        double depth(OrthoView view) {
            double sum = 0;
            int n = 0;
            for (int i = 0; i + 2 < points.length; i += 3) {
                sum += view.depth(points[i], points[i + 1], points[i + 2]);
                n++;
            }
            return n == 0 ? 0 : sum / n;
        }
    }
}
