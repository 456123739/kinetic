package com.kinetic.hitbox;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 从内置模型资源烘焙一副静止姿态的命中形状。 */
public final class BuiltinRig {

    private BuiltinRig() {
    }

    /** 烘焙内置 `2_steve` 的逐立方体形状；资源缺失返回 null。 */
    public static RigTemplate baked() {
        List<Bone> bones = bones("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return bones == null ? null : PerBoneBoxes.bakePerCube("2_steve", bones);
    }

    /** 读一份骨骼表。 */
    public static List<Bone> bones(String path) {
        try (Reader reader = new InputStreamReader(
                BuiltinRig.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            return new ArrayList<>(new Gson().fromJson(
                    root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
        } catch (Exception e) {
            return null;
        }
    }
}
