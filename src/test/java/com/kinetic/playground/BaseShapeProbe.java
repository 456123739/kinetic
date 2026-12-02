package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.BaseShapes;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.HumanoidRigBake;
import com.kinetic.hitbox.RigTemplate;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 打印四组基形包络的包围盒：{@code ./gradlew runPlayground -PplaygroundMainClass=com.kinetic.playground.BaseShapeProbe}。 */
public final class BaseShapeProbe {

    private BaseShapeProbe() {
    }

    public static void main(String[] args) {
        for (String variant : new String[]{"2_steve", "1_alex"}) {
            RigTemplate animated = HumanoidRigBake.bake(variant, loadBones(variant));
            JsonObject anims = loadAnimations(variant);
            List<RigTemplate> shapes = BaseShapes.bakeAll(animated, anims);
            System.out.printf("== %s == 源骨架 %d 盒%n", variant, animated.boxCount());
            BaseShapes.Kind[] kinds = BaseShapes.Kind.values();
            for (int i = 0; i < shapes.size(); i++) {
                RigTemplate t = shapes.get(i);
                if (t == null) {
                    System.out.printf("  %-9s 资源缺失%n", kinds[i]);
                    continue;
                }
                HitRig rig = new HitRigBuilder(t).rebuild();
                System.out.printf("  %-9s 盒=%2d 宽=%5.3f 高=%5.3f 长=%5.3f  y[%6.3f,%6.3f] z[%6.3f,%6.3f]%n",
                        kinds[i], rig.boxCount(),
                        rig.maxX() - rig.minX(), rig.maxY() - rig.minY(), rig.maxZ() - rig.minZ(),
                        rig.minY(), rig.maxY(), rig.minZ(), rig.maxZ());
            }
        }
    }

    private static List<Bone> loadBones(String variant) {
        JsonObject root = readJson("/assets/kinetic/builtin/misc/" + variant + "/models/main.json");
        Geometry geometry = new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class);
        return new ArrayList<>(geometry.bones);
    }

    private static JsonObject loadAnimations(String variant) {
        return readJson("/assets/kinetic/builtin/misc/" + variant + "/animations/main.animation.json");
    }

    private static JsonObject readJson(String path) {
        try (Reader reader = new InputStreamReader(
                BaseShapeProbe.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
