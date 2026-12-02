package com.kinetic.hitbox;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 读取内置玩家模型的几何，供命中骨架的烘焙与校验使用。 */
final class BuiltinHitboxFixture {

    static final String STEVE = "2_steve";
    static final String ALEX = "1_alex";

    private BuiltinHitboxFixture() {
    }

    static List<Bone> bones(String variant) {
        String path = "/assets/kinetic/builtin/misc/" + variant + "/models/main.json";
        var stream = BuiltinHitboxFixture.class.getResourceAsStream(path);
        if (stream == null) {
            throw new IllegalStateException("missing builtin geometry: " + path);
        }
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray geometries = root.getAsJsonArray("minecraft:geometry");
            Geometry geometry = new Gson().fromJson(geometries.get(0), Geometry.class);
            return geometry.bones;
        } catch (IOException e) {
            throw new IllegalStateException("cannot read builtin geometry: " + path, e);
        }
    }

    /** 主动画表（walk / sneak / ride / climbing / prone 层都在这个文件里）。 */
    static com.google.gson.JsonObject animations(String variant) {
        String path = "/assets/kinetic/builtin/misc/" + variant + "/animations/main.animation.json";
        var stream = BuiltinHitboxFixture.class.getResourceAsStream(path);
        if (stream == null) {
            throw new IllegalStateException("missing builtin animations: " + path);
        }
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException e) {
            throw new IllegalStateException("cannot read builtin animations: " + path, e);
        }
    }

    static RigTemplate template(String variant) {
        return HumanoidRigBake.bake(variant, bones(variant));
    }
}
