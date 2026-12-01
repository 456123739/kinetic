package com.kinetic.client.animation;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the airborne animation contract:
 *
 * <ul>
 *   <li>the jump arcs are one-shot and hand over to a looping {@code fall} clip;</li>
 *   <li>the first jump key equals the gait frame the player took off from, and the last key
 *       equals the first {@code fall} key, so both hand-overs are pose-continuous;</li>
 *   <li>airborne arms stay close to the body (no back splay, no walking-style swing);</li>
 *   <li>the two jump arcs remain visibly different actions;</li>
 *   <li>the curves are baked to dense keys so the in-game linear runtime reproduces the
 *       reviewed timing.</li>
 * </ul>
 */
class MovementAnimationAssetTest {
    private static final List<String> MODELS = List.of("2_steve", "1_alex");
    private static final Set<String> EXPECTED_BONES = Set.of(
            "Root", "UpBody", "UpperBody", "DownBody", "Head",
            "LeftArm", "RightArm", "LeftForeArm", "RightForeArm",
            "LeftLeg", "RightLeg", "LeftLowerLeg", "RightLowerLeg",
            "LeftFoot", "RightFoot");

    /** Take-off keys must match the gait clips these phases were extracted from. */
    private static final String WALK_TAKEOFF_KEY = "0.5";
    private static final String RUN_TAKEOFF_KEY = "0.29";
    private static final double TAKEOFF_TOLERANCE_DEG = 3.0;
    private static final double AIR_ARM_TOLERANCE_DEG = 32.0;
    private static final int MIN_BAKED_KEYS = 15;

    @Test
    void airborneClipsFormAContinuousNonLoopingArc() throws Exception {
        for (var model : MODELS) {
            var animations = animations(model);
            var walking = require(animations, "walking_jump", model);
            var sprint = require(animations, "sprint_jump", model);
            var fall = require(animations, "fall", model);

            assertFalse(walking.get("loop").getAsBoolean(), model + ": walking jump must be one-shot");
            assertFalse(sprint.get("loop").getAsBoolean(), model + ": sprint jump must be one-shot");
            assertTrue(fall.get("loop").getAsBoolean(), model + ": fall must loop");

            assertEquals(0.60, walking.get("animation_length").getAsDouble(), 1e-6);
            assertEquals(0.60, sprint.get("animation_length").getAsDouble(), 1e-6);
            assertEquals(1.0, fall.get("animation_length").getAsDouble(), 1e-6);

            for (var clip : List.of(walking, sprint, fall)) {
                assertEquals(EXPECTED_BONES, clip.getAsJsonObject("bones").keySet(),
                        model + ": bone coverage");
            }

            // Jump end == fall start on every channel: the hand-over cannot pop.
            for (var jump : List.of(walking, sprint)) {
                var endKey = String.valueOf(jump.get("animation_length").getAsDouble());
                for (var bone : EXPECTED_BONES) {
                    var jumpChannels = jump.getAsJsonObject("bones").getAsJsonObject(bone);
                    var fallChannels = fall.getAsJsonObject("bones").getAsJsonObject(bone);
                    for (var channel : List.of("rotation", "position")) {
                        var jumpSeries = jumpChannels.getAsJsonObject(channel);
                        var fallSeries = fallChannels.getAsJsonObject(channel);
                        if (jumpSeries == null || fallSeries == null) {
                            continue;
                        }
                        assertEquals(fallSeries.get("0.0").toString(),
                                jumpSeries.get(endKey).toString(),
                                model + ": jump end must equal the fall entry pose for " + bone + "." + channel);
                    }
                }
            }

            // The fall loop closes on itself.
            var fallEnd = String.valueOf(fall.get("animation_length").getAsDouble());
            for (var bone : EXPECTED_BONES) {
                var channels = fall.getAsJsonObject("bones").getAsJsonObject(bone);
                for (var channel : List.of("rotation", "position")) {
                    var series = channels.getAsJsonObject(channel);
                    if (series == null) {
                        continue;
                    }
                    assertEquals(series.get("0.0").toString(), series.get(fallEnd).toString(),
                            model + ": fall loop must close for " + bone + "." + channel);
                }
            }

            assertBaked(animations, "walking_jump", model);
            assertBaked(animations, "sprint_jump", model);
            assertBaked(animations, "fall", model);

            assertTakeoffMatches(animations, "walking_jump", "walk", WALK_TAKEOFF_KEY, model);
            assertTakeoffMatches(animations, "sprint_jump", "run", RUN_TAKEOFF_KEY, model);

            assertAirborneArmsStayClose(walking, model + "/walking_jump");
            assertAirborneArmsStayClose(sprint, model + "/sprint_jump");
        }
    }

    @Test
    void walkingHopAndSprintLeapRemainDifferentActions() throws Exception {
        for (var model : MODELS) {
            var animations = animations(model);
            var walking = animations.getAsJsonObject("walking_jump");
            var sprint = animations.getAsJsonObject("sprint_jump");
            var fall = animations.getAsJsonObject("fall");

            double walkingLean = maxLean(walking);
            double sprintLean = maxLean(sprint);
            assertTrue(sprintLean - walkingLean >= 8,
                    model + ": sprint must lean further than the walking hop ("
                            + walkingLean + " vs " + sprintLean + ")");

            double walkingScissor = maxScissor(walking);
            double sprintScissor = maxScissor(sprint);
            assertTrue(sprintScissor - walkingScissor >= 30,
                    model + ": sprint scissor must be much longer than the hop ("
                            + walkingScissor + " vs " + sprintScissor + ")");

            assertTrue(maxRootLift(sprint) > maxRootLift(walking),
                    model + ": sprint arc must rise higher than the hop");
            assertTrue(maxKnee(sprint) > maxKnee(walking),
                    model + ": sprint must tuck deeper than the hop");

            // The airborne pose is shared, so the landing hand-over is identical for both arcs.
            assertEquals(fall.getAsJsonObject("bones").getAsJsonObject("LeftLeg")
                            .getAsJsonObject("rotation").get("0.0").toString(),
                    walking.getAsJsonObject("bones").getAsJsonObject("LeftLeg")
                            .getAsJsonObject("rotation").get("0.6").toString(),
                    model + ": shared airborne leg pose");
        }
    }

    private static void assertBaked(JsonObject animations, String name, String model) {
        var bones = animations.getAsJsonObject(name).getAsJsonObject("bones");
        for (var bone : bones.entrySet()) {
            var rotation = bone.getValue().getAsJsonObject().getAsJsonObject("rotation");
            if (rotation == null) {
                continue;
            }
            assertTrue(rotation.size() >= MIN_BAKED_KEYS,
                    model + "/" + name + "/" + bone.getKey() + ": expected baked curve keys");
            assertNoLargeRotationJumps(rotation, model + "/" + name + "/" + bone.getKey());
        }
    }

    private static void assertTakeoffMatches(JsonObject animations, String jumpName, String gaitName,
                                             String gaitKey, String model) {
        var jump = animations.getAsJsonObject(jumpName).getAsJsonObject("bones");
        var gait = animations.getAsJsonObject(gaitName).getAsJsonObject("bones");
        for (var bone : jump.entrySet()) {
            var jumpRotation = bone.getValue().getAsJsonObject().getAsJsonObject("rotation");
            var gaitBone = gait.getAsJsonObject(bone.getKey());
            if (jumpRotation == null || gaitBone == null) {
                continue;
            }
            var gaitRotation = gaitBone.getAsJsonObject("rotation");
            if (gaitRotation == null) {
                continue;
            }
            var expected = sample(gaitRotation, Double.parseDouble(gaitKey));
            var actual = jumpRotation.getAsJsonArray("0.0");
            for (var axis = 0; axis < 3; axis++) {
                assertTrue(Math.abs(expected[axis] - actual.get(axis).getAsDouble())
                                <= TAKEOFF_TOLERANCE_DEG,
                        model + ": " + jumpName + " take-off must match " + gaitName + "@" + gaitKey
                                + " on " + bone.getKey() + " axis " + axis);
            }
        }
    }

    private static void assertAirborneArmsStayClose(JsonObject clip, String label) {
        var bones = clip.getAsJsonObject("bones");
        var length = clip.get("animation_length").getAsDouble();
        for (var bone : List.of("LeftArm", "RightArm")) {
            var rotation = bones.getAsJsonObject(bone).getAsJsonObject("rotation");
            for (var key : rotation.keySet()) {
                if (Double.parseDouble(key) < 0.10 || Double.parseDouble(key) > length) {
                    continue;
                }
                var value = rotation.getAsJsonArray(key);
                assertTrue(Math.abs(value.get(0).getAsDouble()) <= AIR_ARM_TOLERANCE_DEG,
                        label + ": " + bone + " must not swing far fore/aft while airborne (t=" + key + ")");
                assertTrue(Math.abs(value.get(2).getAsDouble()) <= 32.0,
                        label + ": " + bone + " must not splay wide while airborne (t=" + key + ")");
            }
        }
    }

    /** Linear sample of a gait channel; the gait keys rarely land exactly on the phase. */
    private static double[] sample(JsonObject series, double time) {
        var times = new ArrayList<Double>();
        for (var key : series.keySet()) {
            times.add(Double.parseDouble(key));
        }
        times.sort(Double::compare);
        if (time <= times.get(0)) {
            return vector(series, times.get(0));
        }
        if (time >= times.get(times.size() - 1)) {
            return vector(series, times.get(times.size() - 1));
        }
        for (var i = 1; i < times.size(); i++) {
            if (time <= times.get(i)) {
                var a = vector(series, times.get(i - 1));
                var b = vector(series, times.get(i));
                double span = times.get(i) - times.get(i - 1);
                double f = span <= 0 ? 0 : (time - times.get(i - 1)) / span;
                return new double[]{
                        a[0] + (b[0] - a[0]) * f,
                        a[1] + (b[1] - a[1]) * f,
                        a[2] + (b[2] - a[2]) * f};
            }
        }
        return new double[3];
    }

    private static double[] vector(JsonObject series, double time) {
        var array = series.getAsJsonArray(String.valueOf(time));
        if (array == null) {
            for (var key : series.keySet()) {
                if (Double.parseDouble(key) == time) {
                    array = series.getAsJsonArray(key);
                    break;
                }
            }
        }
        assertNotNull(array, "missing key " + time);
        return new double[]{
                array.get(0).getAsDouble(), array.get(1).getAsDouble(), array.get(2).getAsDouble()};
    }

    private static double maxLean(JsonObject clip) {
        var bones = clip.getAsJsonObject("bones");
        double max = Double.NEGATIVE_INFINITY;
        for (var key : bones.getAsJsonObject("UpBody").getAsJsonObject("rotation").keySet()) {
            double total = rotationX(bones, "UpBody", key) + rotationX(bones, "UpperBody", key);
            max = Math.max(max, total);
        }
        return max;
    }

    private static double maxScissor(JsonObject clip) {
        var bones = clip.getAsJsonObject("bones");
        double max = 0;
        for (var key : bones.getAsJsonObject("LeftLeg").getAsJsonObject("rotation").keySet()) {
            max = Math.max(max,
                    Math.abs(rotationX(bones, "RightLeg", key) - rotationX(bones, "LeftLeg", key)));
        }
        return max;
    }

    private static double maxRootLift(JsonObject clip) {
        var position = clip.getAsJsonObject("bones").getAsJsonObject("Root").getAsJsonObject("position");
        double max = 0;
        for (var key : position.keySet()) {
            max = Math.max(max, position.getAsJsonArray(key).get(1).getAsDouble());
        }
        return max;
    }

    private static double maxKnee(JsonObject clip) {
        return Math.max(maxAbs(clip, "LeftLowerLeg"), maxAbs(clip, "RightLowerLeg"));
    }

    private static double maxAbs(JsonObject clip, String bone) {
        var rotation = clip.getAsJsonObject("bones").getAsJsonObject(bone).getAsJsonObject("rotation");
        double max = 0;
        for (var key : rotation.keySet()) {
            max = Math.max(max, Math.abs(rotation.getAsJsonArray(key).get(0).getAsDouble()));
        }
        return max;
    }

    private static double rotationX(JsonObject bones, String bone, String key) {
        var rotation = bones.getAsJsonObject(bone).getAsJsonObject("rotation");
        return rotation.has(key) ? rotation.getAsJsonArray(key).get(0).getAsDouble() : 0.0;
    }

    private static JsonObject animations(String model) throws Exception {
        var path = "/assets/kinetic/builtin/misc/" + model + "/animations/main.animation.json";
        try (var in = MovementAnimationAssetTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("animations");
        }
    }

    private static JsonObject require(JsonObject animations, String name, String model) {
        var result = animations.getAsJsonObject(name);
        assertNotNull(result, model + ": missing " + name);
        return result;
    }

    private static void assertNoLargeRotationJumps(JsonObject series, String label) {
        var times = new ArrayList<>(series.keySet());
        times.sort((a, b) -> Double.compare(Double.parseDouble(a), Double.parseDouble(b)));
        for (var i = 1; i < times.size(); i++) {
            var previous = series.getAsJsonArray(times.get(i - 1));
            var current = series.getAsJsonArray(times.get(i));
            for (var axis = 0; axis < 3; axis++) {
                assertTrue(Math.abs(current.get(axis).getAsDouble() - previous.get(axis).getAsDouble()) <= 180,
                        label + " has a discontinuous rotation");
            }
        }
    }
}
