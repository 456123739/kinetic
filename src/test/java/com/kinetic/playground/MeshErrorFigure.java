package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Cube;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.BaseShapes;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigBone;
import com.kinetic.hitbox.RigBox;
import com.kinetic.hitbox.RigTemplate;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Stroke;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * B 方案（11 个部件盒）相对**真实网格**（46 个立方体）的误差。
 *
 * <p>之前那张对比图里 B 的多判恒为 0，因为拿 B 和它自己比。这里改成拿 B 和渲染网格比：
 * 灰＝盒覆盖到空气（多判），洋红＝网格伸出盒外（漏判）。网格按每个立方体一个盒建模板，
 * 与部件盒共用同一套骨骼与姿态，因此差异只来自"盒拟合立方体"这一步。
 *
 * <p>注意：烘焙器会跳过带自身旋转的立方体（模型里有 4 个）。本探针把它们按轴对齐包围盒计入网格，
 * 因此那 4 个立方体在网格侧会出现、在部件盒侧没有——这正是要暴露的漏判来源之一。
 */
public final class MeshErrorFigure {

    private static final int CELL_W = 380;
    private static final int CELL_H = 400;
    private static final int PAD = 18;
    private static final Font SMALL = new Font("SansSerif", Font.PLAIN, 11);
    private static final Font TINY = new Font("SansSerif", Font.PLAIN, 10);
    /** 模型单位 → 格。 */
    private static final double SCALE = 1.0 / 16.0;

    private MeshErrorFigure() {
    }

    public static void main(String[] args) {
        List<Bone> bones = loadBones();
        RigTemplate mesh = meshTemplate(bones);
        RigTemplate parts = HumanoidRigBake.bake("2_steve", bones);
        JsonObject animations = loadAnimations();
        System.out.printf("网格模板 %d 盒，部件模板 %d 盒%n", mesh.boxCount(), parts.boxCount());

        String[] poses = {"walk", "climbing"};
        double[] phases = {0.25, 0.0};
        String[] names = {"站立（walk 相位 .25）", "匍匐（climbing）"};

        BufferedImage image = new BufferedImage(CELL_W * 2, CELL_H * poses.length + 30,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x10, 0x12, 0x16));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setFont(SMALL);
        g.setColor(new Color(0xd0, 0xd6, 0xe0));
        g.drawString("顶视：灰＝盒盖到空气（多判）  洋红＝网格伸出盒外（漏判）", 14, 18);
        g.drawString("侧视", CELL_W + 14, 18);

        for (int row = 0; row < poses.length; row++) {
            HitRig partRig = posed(parts, animations, poses[row], phases[row]);
            HitRig meshRig = posed(mesh, animations, poses[row], phases[row]);
            double over = drawCell(g, 0, row, names[row] + " · 顶视", partRig, meshRig, 2);
            double miss = drawCell(g, 1, row, names[row] + " · 侧视", partRig, meshRig, 1);
            System.out.printf("%-22s 顶视多判/漏判 %.1f%%  侧视 %.1f%%%n", names[row], over, miss);
        }
        g.dispose();

        File out = new File("build/figures/mesh-error.png");
        out.getParentFile().mkdirs();
        try {
            javax.imageio.ImageIO.write(image, "png", out);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        System.out.println("wrote " + out.getAbsolutePath());
    }

    private static HitRig posed(RigTemplate template, JsonObject animations, String animation,
                                double phase) {
        return BaseShapes.poseRig(template, animations, animation, phase);
    }

    /** 每个立方体一个盒，挂到它的骨骼上；带自身旋转的立方体取其轴对齐包围盒。 */
    private static RigTemplate meshTemplate(List<Bone> bones) {
        Map<String, Integer> index = new HashMap<>();
        List<RigBone> rigBones = new ArrayList<>();
        List<Cube> ordered = new ArrayList<>();
        List<Bone> owners = new ArrayList<>();
        collect(bones, null, index, rigBones, ordered, owners);

        List<RigBox> boxes = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            Cube cube = ordered.get(i);
            if (cube.origin == null || cube.size == null) {
                continue;
            }
            if (cube.size[0] <= 0 || cube.size[1] <= 0 || cube.size[2] <= 0) {
                continue;
            }
            Bone bone = owners.get(i);
            // 与烘焙器一致：立方体自己的 inflate 优先，否则用骨骼的。
            double inflate = cube.inflate != null ? cube.inflate
                    : (bone.inflate != 0 ? bone.inflate : 0);
            double x0 = -(cube.origin[0] + cube.size[0]) - inflate;
            double x1 = -cube.origin[0] + inflate;
            double y0 = cube.origin[1] - inflate;
            double y1 = cube.origin[1] + cube.size[1] + inflate;
            double z0 = cube.origin[2] - inflate;
            double z1 = cube.origin[2] + cube.size[2] + inflate;
            boxes.add(new RigBox(index.get(owners.get(i).name),
                    (x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2,
                    Math.max((x1 - x0) / 2, 1e-4), Math.max((y1 - y0) / 2, 1e-4),
                    Math.max((z1 - z0) / 2, 1e-4), HitPart.BODY));
        }
        return new RigTemplate("mesh", rigBones, boxes, SCALE, SCALE, SCALE);
    }

    private static void collect(List<Bone> bones, String parent, Map<String, Integer> index,
                                List<RigBone> rigBones, List<Cube> cubes, List<Bone> owners) {
        for (Bone bone : bones) {
            index.put(bone.name, rigBones.size());
            int parentIndex = parent == null ? RigBone.ROOT : index.get(parent);
            float[] p = bone.pivot == null ? new float[]{0, 0, 0} : bone.pivot;
            // 骨骼自带的静止旋转必须一起搬过来：渲染侧对 rx/ry 取反、rz 不动。
            float[] r = bone.rotation == null ? new float[]{0, 0, 0} : bone.rotation;
            rigBones.add(new RigBone(bone.name, parentIndex, -p[0], p[1], p[2],
                    -Math.toRadians(r[0]), -Math.toRadians(r[1]), Math.toRadians(r[2])));
            if (bone.cubes != null) {
                for (Cube cube : bone.cubes) {
                    cubes.add(cube);
                    owners.add(bone);
                }
            }

        }
    }

    private static double drawCell(Graphics2D g, int col, int row, String title,
                                   HitRig shape, HitRig mesh, int axis) {
        int ox = col * CELL_W;
        int oy = 26 + row * CELL_H;
        g.setColor(new Color(0x18, 0x1c, 0x22));
        g.fillRect(ox + 5, oy + 5, CELL_W - 10, CELL_H - 10);
        g.setColor(new Color(0xc8, 0xd2, 0xe0));
        g.drawString(title, ox + 14, oy + 20);

        double uMin, uMax, vMin, vMax;
        if (axis == 2) {
            uMin = Math.min(shape.minX(), mesh.minX()) - 0.1;
            uMax = Math.max(shape.maxX(), mesh.maxX()) + 0.1;
            vMin = Math.min(shape.minZ(), mesh.minZ()) - 0.1;
            vMax = Math.max(shape.maxZ(), mesh.maxZ()) + 0.1;
        } else {
            uMin = Math.min(shape.minZ(), mesh.minZ()) - 0.1;
            uMax = Math.max(shape.maxZ(), mesh.maxZ()) + 0.1;
            vMin = Math.min(shape.minY(), mesh.minY()) - 0.1;
            vMax = Math.max(shape.maxY(), mesh.maxY()) + 0.1;
        }
        int availW = CELL_W - 2 * PAD;
        int availH = CELL_H - 2 * PAD - 40;
        double scale = Math.min(availW / (uMax - uMin), availH / (vMax - vMin));
        int gridW = (int) Math.round((uMax - uMin) * scale);
        int gridH = (int) Math.round((vMax - vMin) * scale);
        int gx0 = ox + (CELL_W - gridW) / 2;
        int gy0 = oy + PAD + 14 + (availH - gridH) / 2;

        boolean[][] inShapeGrid = new boolean[gridH][gridW];
        boolean[][] inMeshGrid = new boolean[gridH][gridW];
        for (int py = 0; py < gridH; py++) {
            double v = vMin + (py + 0.5) / scale;
            for (int px = 0; px < gridW; px++) {
                double u = uMin + (px + 0.5) / scale;
                inShapeGrid[py][px] = axis == 2
                        ? shape.raycast(u, -8, v, 0, 1, 0, 16)
                        : shape.raycast(-8, v, u, 1, 0, 0, 16);
                inMeshGrid[py][px] = axis == 2
                        ? mesh.raycast(u, -8, v, 0, 1, 0, 16)
                        : mesh.raycast(-8, v, u, 1, 0, 0, 16);
            }
        }
        int over = 0;
        int miss = 0;
        for (int py = 0; py < gridH; py++) {
            for (int px = 0; px < gridW; px++) {
                boolean inShape = inShapeGrid[py][px];
                boolean inMesh = inMeshGrid[py][px];
                if (!inShape && !inMesh) {
                    continue;
                }
                // 3×3 邻域内几何关系发生变化就算边界：浮点边界处的单像素翻转让没人能读，
                // 也不代表真实的拟合误差。
                boolean boundary = false;
                for (int dy = -1; dy <= 1 && !boundary; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int y = py + dy;
                        int x = px + dx;
                        if (y < 0 || x < 0 || y >= gridH || x >= gridW) {
                            continue;
                        }
                        if (inShapeGrid[y][x] != inShape || inMeshGrid[y][x] != inMesh) {
                            boundary = true;
                            break;
                        }
                    }
                }
                if (!inShape) {
                    if (!boundary) {
                        miss++;
                    }
                    g.setColor(new Color(0xe0, 0x4a, 0xc0));
                } else if (!inMesh) {
                    if (!boundary) {
                        over++;
                    }
                    g.setColor(new Color(0x78, 0x84, 0x96));
                } else {
                    g.setColor(new Color(0x4f, 0x9d, 0xff));
                }
                g.fillRect(gx0 + px, gy0 + py, 1, 1);
            }
        }

        Stroke previous = g.getStroke();
        g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                new float[]{5f, 3f}, 0f));
        g.setColor(new Color(0xff, 0x4d, 0x4d));
        g.drawRect(gx0 + (int) Math.round((-(axis == 2 ? 0.3 : 0.3) - uMin) * scale), gy0,
                0, 0);
        g.setStroke(previous);

        double area = gridW * (double) gridH;
        g.setFont(TINY);
        g.setColor(new Color(0x9a, 0xa4, 0xb4));
        g.drawString(String.format("多判 %.1f%%   漏判 %.1f%%",
                100.0 * over / area, 100.0 * miss / area), ox + 14, oy + CELL_H - 12);
        g.setFont(SMALL);
        return axis == 2 ? 100.0 * over / area : 100.0 * miss / area;
    }

    private static List<Bone> loadBones() {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        Geometry geometry = new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class);
        return new ArrayList<>(geometry.bones);
    }

    private static JsonObject loadAnimations() {
        return readJson("/assets/kinetic/builtin/misc/2_steve/animations/main.animation.json");
    }

    private static JsonObject readJson(String path) {
        try (Reader reader = new InputStreamReader(
                MeshErrorFigure.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
