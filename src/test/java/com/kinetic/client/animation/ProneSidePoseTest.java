package com.kinetic.client.animation;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 侧躺换弹的侧身量：70° 太夸张，会把枪连带抬得很高。45° 保留侧躺辨识度，
 * 同时让身体更接近地面；横向位移也从接近一格收到 0.65 格。
 */
class ProneSidePoseTest {
    @Test
    void reloadKeepsAShallowSideRollAndSmallLateralShift() throws Exception {
        for (var model : List.of("1_alex", "2_steve")) {
            var clip = animations(model).getAsJsonObject("prone:action:reload");
            assertNotNull(clip, model);
            var body = clip.getAsJsonObject("bones").getAsJsonObject("MAllBody");
            var yaw = body.getAsJsonArray("rotation").get(1).getAsString();
            var shift = body.getAsJsonArray("position").get(2).getAsString();
            assertTrue(yaw.contains("45.0000*kinetic.prone_roll"),
                    model + ": side roll must stay shallow, got " + yaw);
            assertTrue(shift.contains("0.6500"), model + ": lateral shift too large, got " + shift);
            assertTrue(!yaw.contains("70.0") && !shift.contains("0.9642"),
                    model + ": old exaggerated pose leaked back");
        }
    }

    private static JsonObject animations(String model) throws Exception {
        var path = "/assets/kinetic/builtin/misc/" + model + "/animations/main.animation.json";
        try (var in = ProneSidePoseTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("animations");
        }
    }
}
