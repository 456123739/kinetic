package com.kinetic.client.animation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.client.animation.predicate.PronePredicate;
import com.kinetic.geckolib3.core.builder.LoopType;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 趴下侧躺的蓄力必须是"举到位后停住"，而不是每 1.2 秒把手弹回起点。
 *
 * <p>该片段的首末帧本来就不同（单向抬臂），所以循环类型才是语义的一部分；这里同时钉住
 * 分型函数与两套内置骨骼的资产，避免以后又退回 {@code LOOP}。
 */
class ProneGrenadeHoldTest {

    @Test
    void grenadeChargesHoldWhileThrowStaysOneShot() {
        assertEquals(LoopType.HOLD_ON_LAST_FRAME,
                PronePredicate.loopTypeFor(ProneAction.Kind.GRENADE),
                "蓄力必须停在最后一帧，否则会反复起手");
        assertEquals(LoopType.PLAY_ONCE,
                PronePredicate.loopTypeFor(ProneAction.Kind.THROW),
                "脱手沿是一次性的");
        assertEquals(LoopType.LOOP, PronePredicate.loopTypeFor(ProneAction.Kind.MEDICAL));
        assertEquals(LoopType.PLAY_ONCE, PronePredicate.loopTypeFor(ProneAction.Kind.RELOAD));
        assertEquals(LoopType.LOOP, PronePredicate.loopTypeFor(ProneAction.Kind.OTHER));
        assertEquals(LoopType.LOOP, PronePredicate.loopTypeFor(ProneAction.Kind.NONE));
    }

    @Test
    void builtinGrenadeClipsAreAuthoredAsOneWayWindUps() throws Exception {
        for (var model : List.of("1_alex", "2_steve")) {
            var clip = animations(model).getAsJsonObject("prone:action:grenade");
            assertNotNull(clip, model + ": missing prone:action:grenade");
            assertEquals("HOLD_ON_LAST_FRAME", clip.get("loop").getAsString(),
                    model + ": 资产必须声明为保持最后一帧");
            var length = clip.get("animation_length").getAsDouble();
            assertTrue(length > 0.5 && length < 3.0,
                    model + ": 蓄力长度应在一次呼吸量级，实际 " + length);

            // A wind-up, not a cycle: at least one channel must end on a different value.
            var bones = clip.getAsJsonObject("bones");
            var differing = new ArrayList<String>();
            for (var bone : bones.entrySet()) {
                var channel = bone.getValue().getAsJsonObject().get("rotation");
                // 静态通道写成 molang 数组，没有关键帧可比。
                if (channel == null || !channel.isJsonObject()) {
                    continue;
                }
                var rotation = channel.getAsJsonObject();
                var keys = sortedKeys(rotation);
                var first = value(rotation.get(keys.get(0)));
                var last = value(rotation.get(keys.get(keys.size() - 1)));
                if (!first.equals(last)) {
                    differing.add(bone.getKey());
                }
            }
            assertNotEquals(List.of(), differing,
                    model + ": 若首末帧相同说明是循环片段，按 LOOP 播也看不出问题，"
                            + "该测试就失去意义");
        }
    }

    private static List<String> sortedKeys(JsonObject series) {
        var keys = new ArrayList<>(series.keySet());
        keys.sort((a, b) -> Double.compare(Double.parseDouble(a), Double.parseDouble(b)));
        return keys;
    }

    private static JsonElement value(JsonElement element) {
        if (element.isJsonObject()) {
            var object = element.getAsJsonObject();
            if (object.has("post")) {
                return object.get("post");
            }
            if (object.has("pre")) {
                return object.get("pre");
            }
        }
        return element;
    }

    private static JsonObject animations(String model) throws Exception {
        var path = "/assets/kinetic/builtin/misc/" + model + "/animations/main.animation.json";
        try (var in = ProneGrenadeHoldTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("animations");
        }
    }
}
