package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigPoses;
import com.kinetic.hitbox.RigTemplate;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 形状统计探针：站立与趴下时的命中体积、与原版碰撞箱的重叠比例。
 *
 * <p>跑法：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.HitRigShapeProbe}。
 * 数值用于命中形状的决策文档，避免用"感觉更准"当论据。
 */
public final class HitRigShapeProbe {

    /** 原版站立/趴下碰撞箱。 */
    private static final double[] STAND_BOX = {-0.3, 0, -0.3, 0.3, 1.8, 0.3};
    private static final double[] PRONE_BOX = {-0.3, 0, -0.3, 0.3, 0.6, 0.3};

    private HitRigShapeProbe() {
    }

    public static void main(String[] args) throws Exception {
        List<Bone> bones = loadBones();
        for (String variant : List.of("2_steve", "1_alex")) {
            RigTemplate template = HumanoidRigBake.bake(variant,
                    variant.equals("2_steve") ? bones : loadBones(variant));
            HitRigBuilder builder = new HitRigBuilder(template);
            HitRig stand = builder.rebuild();
            double rigVolume = volume(stand);
            double boxVolume = volume(STAND_BOX);
            double exact = exactVolume(template);
            System.out.printf("%s 站立：解析体积 %.4f m³（网格 %.4f），原版碰撞箱 %.4f m³，比值 %.1f%%%n",
                    variant, exact, rigVolume, boxVolume, 100 * exact / boxVolume);
            double head = exactPartVolume(template, HitPart.HEAD);
            System.out.printf("%s 头部：%.4f m³（原版碰撞箱的 %.1f%%）%n",
                    variant, head, 100 * head / boxVolume);

            HitRig prone = RigPoses.lying(new HitRigBuilder(template));
            double proneVolume = volume(prone);
            double inside = volumeInside(prone, PRONE_BOX);
            System.out.printf("%s 趴下：命中体积 %.4f m³，包围盒 z[%.3f, %.3f] y[%.3f, %.3f]%n",
                    variant, proneVolume, prone.minZ(), prone.maxZ(), prone.minY(), prone.maxY());
            System.out.printf("%s 趴下：落在 0.6³ 碰撞箱内的比例 %.1f%%（箱内体积 %.4f m³）%n",
                    variant, 100 * inside / volume(prone), inside);
        }
    }

    /**
     * 解析体积：盒的旋转不改变体积，所以直接由模板的半长与三轴缩放求和。
     * 网格法在薄盒上会低 2~3%（边界丢一层采样点），解析值才是准的。
     */
    private static double exactPartVolume(RigTemplate template, HitPart part) {
        double scale = template.scaleX() * template.scaleY() * template.scaleZ();
        double sum = 0;
        for (var box : template.boxes()) {
            if (box.part() == part) {
                sum += 8 * box.hx() * box.hy() * box.hz() * scale;
            }
        }
        return sum;
    }

    private static double exactVolume(RigTemplate template) {
        double scale = template.scaleX() * template.scaleY() * template.scaleZ();
        double sum = 0;
        for (var box : template.boxes()) {
            sum += 8 * box.hx() * box.hy() * box.hz() * scale;
        }
        return sum;
    }

    /** 用 1/128 格的网格估算命中形状体积。 */
    private static double volume(HitRig rig) {
        return volumeOf(rig, null);
    }

    private static double volumeOf(HitRig rig, HitPart only) {
        double step = 1.0 / 128;
        long count = 0;
        for (double x = rig.minX() + step / 2; x < rig.maxX(); x += step) {
            for (double y = rig.minY() + step / 2; y < rig.maxY(); y += step) {
                for (double z = rig.minZ() + step / 2; z < rig.maxZ(); z += step) {
                    boolean inside = only == null
                            ? rig.contains(x, y, z)
                            : rig.containsPart(only, x, y, z);
                    if (inside) {
                        count++;
                    }
                }
            }
        }
        return count * step * step * step;
    }

    /** 形状落在给定轴对齐盒内的体积。 */
    private static double volumeInside(HitRig rig, double[] box) {
        double step = 1.0 / 128;
        long count = 0;
        double minX = Math.max(rig.minX(), box[0]);
        double minY = Math.max(rig.minY(), box[1]);
        double minZ = Math.max(rig.minZ(), box[2]);
        double maxX = Math.min(rig.maxX(), box[3]);
        double maxY = Math.min(rig.maxY(), box[4]);
        double maxZ = Math.min(rig.maxZ(), box[5]);
        for (double x = minX + step / 2; x < maxX; x += step) {
            for (double y = minY + step / 2; y < maxY; y += step) {
                for (double z = minZ + step / 2; z < maxZ; z += step) {
                    if (rig.contains(x, y, z)) {
                        count++;
                    }
                }
            }
        }
        return count * step * step * step;
    }

    private static double volume(double[] box) {
        return (box[3] - box[0]) * (box[4] - box[1]) * (box[5] - box[2]);
    }

    private static List<Bone> loadBones() throws Exception {
        return loadBones("2_steve");
    }

    private static List<Bone> loadBones(String variant) throws Exception {
        String path = "/assets/kinetic/builtin/misc/" + variant + "/models/main.json";
        try (Reader reader = new InputStreamReader(
                HitRigShapeProbe.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray geometries = root.getAsJsonArray("minecraft:geometry");
            Geometry geometry = new Gson().fromJson(geometries.get(0), Geometry.class);
            return new ArrayList<>(geometry.bones);
        }
    }
}
