package com.kinetic.playground;

import com.google.gson.*;
import com.kinetic.format.parser.pojo.model.*;
import com.kinetic.hitbox.*;
import java.io.*; import java.nio.charset.StandardCharsets; import java.util.*;

public final class DiffProbe {
    public static void main(String[] a) {
        List<Bone> bones = new ArrayList<>(new Gson().fromJson(read("/assets/kinetic/builtin/misc/2_steve/models/main.json")
                .getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
        RigTemplate shape = PerBoneBoxes.bakePerCube("2_steve", bones);
        System.out.println("shape boxes=" + shape.boxCount());
        // 逐骨骼统计：模板里盒数与 cube 数
        int cubeCount = 0;
        for (Bone b : bones) if (b.cubes != null) for (Cube c : b.cubes) if (PerBoneBoxes.range(c, b) != null) cubeCount++;
        System.out.println("json cubes=" + cubeCount);
        HitRig rig = new HitRigBuilder(shape).rebuild();
        System.out.println("rig boxes=" + rig.boxCount());
        // 是否有退化/零体积
        int zero = 0;
        for (int i = 0; i < rig.boxCount(); i++)
            if (rig.boxHalfX(i) <= 0 || rig.boxHalfY(i) <= 0 || rig.boxHalfZ(i) <= 0) zero++;
        System.out.println("zero-volume=" + zero);
        // 按骨骼统计盒数
        Map<String,Integer> per = new TreeMap<>();
        for (int i = 0; i < rig.boxCount(); i++) per.merge(rig.boxBoneName(i), 1, Integer::sum);
        System.out.println("bones with boxes=" + per.size() + " " + per);
    }
    static JsonObject read(String p) {
        try (Reader r = new InputStreamReader(DiffProbe.class.getResourceAsStream(p), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
