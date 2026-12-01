package com.kinetic.client.compat.parcool;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ParCool 翻滚/落地缓冲不能把整具身体压进地里，也不能悬空。
 *
 * <p>内置动画用 {@code AllBody.position} 的 Y 做高度补偿；之前最低到 -16（一格），
 * 实机上表现为大半身体埋进地面。允许少量穿地（-5）以保留贴地感，但不能回到整格下压。
 */
class ParCoolRollGroundingTest {
    private static final List<String> ROLLS = List.of(
            "parcool:roll_front", "parcool:roll_back",
            "parcool:roll_left", "parcool:roll_right");

    @Test
    void rollClipsKeepOnlyASmallGroundDip() throws Exception {
        for (var model : List.of("1_alex", "2_steve")) {
            var animations = animations(model);
            for (var name : ROLLS) {
                var clip = animations.getAsJsonObject(name);
                assertNotNull(clip, model + ": missing " + name);
                var position = clip.getAsJsonObject("bones")
                        .getAsJsonObject("AllBody")
                        .getAsJsonObject("position");
                var ys = new ArrayList<Float>();
                for (var entry : position.entrySet()) {
                    ys.add(yOf(entry.getValue()));
                }
                assertTrue(!ys.isEmpty(), model + ": " + name + " has no position keys");
                var min = ys.stream().min(Float::compare).orElseThrow();
                var max = ys.stream().max(Float::compare).orElseThrow();
                assertTrue(min >= -6f, model + ": " + name + " sinks too deep: " + min);
                assertTrue(min <= -2f, model + ": " + name + " should keep a small ground contact: " + min);
                assertTrue(max <= 1f, model + ": " + name + " floats above ground: " + max);
            }
        }
    }

    private static float yOf(JsonElement keyframe) {
        var element = keyframe;
        if (element.isJsonObject() && element.getAsJsonObject().has("post")) {
            element = element.getAsJsonObject().get("post");
        }
        return element.getAsJsonArray().get(1).getAsFloat();
    }

    private static JsonObject animations(String model) throws Exception {
        var path = "/assets/kinetic/builtin/misc/" + model + "/animations/parcool.animation.json";
        try (var in = ParCoolRollGroundingTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("animations");
        }
    }
}
