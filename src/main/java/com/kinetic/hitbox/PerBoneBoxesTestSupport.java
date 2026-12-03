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

/** 测试共用的内置模型骨骼表。 */
final class PerBoneBoxesTestSupport {

    private PerBoneBoxesTestSupport() {
    }

    static List<Bone> bones() {
        JsonObject root = read("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        return new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
    }

    private static JsonObject read(String path) {
        try (Reader reader = new InputStreamReader(
                PerBoneBoxesTestSupport.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
