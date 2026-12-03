package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.PerBoneBoxes;
import com.kinetic.hitbox.RigTemplate;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 两种形状来源的体积对照：并集盒会把骨骼内多个立方体之间的缝填实。 */
public final class VolumeProbe {

    private VolumeProbe() {
    }

    public static void main(String[] args) {
        List<Bone> bones = bones();
        double cube = volume(PerBoneBoxes.bakePerCube("2_steve", bones));
        double bone = volume(PerBoneBoxes.bake("2_steve", bones));
        double clustered = volume(PerBoneBoxes.bakeClustered("2_steve", bones, 1.0, 1.0));
        System.out.printf("逐立方体 %.4f m³（基准）%n", cube);
        System.out.printf("每骨骼   %.4f m³（×%.3f）%n", bone, bone / cube);
        System.out.printf("按簇拆   %.4f m³（×%.3f）%n", clustered, clustered / cube);
    }

    private static double volume(RigTemplate template) {
        HitRig rig = new HitRigBuilder(template).rebuild();
        double sum = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            sum += 8 * rig.boxHalfX(i) * rig.boxHalfY(i) * rig.boxHalfZ(i);
        }
        return sum;
    }

    private static List<Bone> bones() {
        JsonObject root = read("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
    }

    private static JsonObject read(String path) {
        try (Reader reader = new InputStreamReader(
                VolumeProbe.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
