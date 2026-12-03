package com.kinetic.playground;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.PerBoneBoxes;
import com.kinetic.hitbox.RigTemplate;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 拆开看 4 倍差距从哪来：单 builder vs 多 builder、字符串 vs 下标 rotate。 */
public final class RebuildCostProbe {

    private static long sink;

    private RebuildCostProbe() {
    }

    public static void main(String[] args) {
        RigTemplate template = template();
        int head = template.indexOf("Head");
        System.out.printf("模板 %d 盒 %d 骨骼，Head=%d%n",
                template.boxCount(), template.boneCount(), head);

        run("A 单 builder，无 rotate", 1, false, head);
        run("B 单 builder + rotate(int)", 1, true, head);
        run("C 16 builder，无 rotate", 16, false, head);
        run("D 16 builder + rotate(int)", 16, true, head);
    }

    private static void run(String label, int builders, boolean rotate, int head) {
        HitRigBuilder[] pool = new HitRigBuilder[builders];
        for (int i = 0; i < builders; i++) {
            pool[i] = new HitRigBuilder(template());
        }
        int iterations = 400_000;
        for (int i = 0; i < 50_000; i++) {
            step(pool, rotate, head, i);
        }
        long[] samples = new long[7];
        for (int r = 0; r < samples.length; r++) {
            long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                step(pool, rotate, head, i);
            }
            samples[r] = (System.nanoTime() - start) / iterations;
        }
        Arrays.sort(samples);
        System.out.printf("%-26s 每次 %6d ns%n", label, samples[3]);
    }

    private static void step(HitRigBuilder[] pool, boolean rotate, int head, int i) {
        HitRigBuilder b = pool[i % pool.length];
        b.reset();
        if (rotate) {
            b.rotate(head, 10, 0, 0);
        }
        sink += b.rebuild().boxCount();
    }

    private static RigTemplate template() {
        JsonObject root = read("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        List<Bone> bones = new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
        return PerBoneBoxes.bakePerCube("2_steve", bones);
    }

    private static JsonObject read(String path) {
        try (Reader reader = new InputStreamReader(
                RebuildCostProbe.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
