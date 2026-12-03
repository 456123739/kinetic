package com.kinetic.hitbox;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 惰性重建的契约：同一 tick 同一槽位只重建一次；没被查询的槽位不重建。
 * 这是"整 tick 成本 ≤ 0.2%"这条验收指标的实现基础——不是靠更快，而是靠做得更少。
 */
class LazyRigsTest {

    private static RigTemplate template() {
        JsonObject root = read("/assets/kinetic/builtin/misc/2_steve/models/main.json");
        List<Bone> bones = new ArrayList<>(new Gson().fromJson(
                root.getAsJsonArray("minecraft:geometry").get(0), Geometry.class).bones);
        return PerBoneBoxes.bakePerCube("2_steve", bones);
    }

    private static JsonObject read(String path) {
        try (Reader reader = new InputStreamReader(
                LazyRigsTest.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }

    @Test
    void onlyTouchedSlotsAreRebuilt() {
        LazyRigs lazy = new LazyRigs(64, template());
        assertEquals(0, lazy.builtThisTick(1), "还没查询就不该有形状");

        // 8 发 × 2 候选 = 16 次查询，槽位 0..15
        for (int slot = 0; slot < 16; slot++) {
            lazy.rig(slot, 1, builder -> { });
        }
        assertEquals(16, lazy.builtThisTick(1),
                "只应重建被查询的 16 个槽位，而不是全部 64 个");
    }

    @Test
    void sameTickSameSlotRebuildsOnce() {
        LazyRigs lazy = new LazyRigs(4, template());
        HitRig first = lazy.rig(0, 7, builder -> { });
        HitRig second = lazy.rig(0, 7, builder -> { });
        assertSame(first, second, "同一 tick 同一槽位必须返回同一个形状");
        assertEquals(1, lazy.builtThisTick(7));
        // 关键：assertSame 会被"构建器原地重写同一个 HitRig"满足，builtThisTick 数的是槽位，
        // 两者都抓不到"守卫被删掉"。审查轮次里把守卫改成 if (true) 后本用例仍然全绿，
        // 所以必须直接断言重建次数。
        assertEquals(1, lazy.rebuilds(), "同一 tick 同一槽位只能重建一次");
    }

    @Test
    void nextTickRebuildsAgain() {
        LazyRigs lazy = new LazyRigs(4, template());
        lazy.rig(0, 1, builder -> { });
        int afterFirst = lazy.rebuilds();
        lazy.rig(0, 2, builder -> { });
        // builtThisTick 只记最后一个建过的 tick，所以换 tick 是否重建要看累计次数。
        assertEquals(1, afterFirst, "第一次查询必须重建");
        assertEquals(2, lazy.rebuilds(), "换 tick 后必须再重建一次");
        assertEquals(1, lazy.builtThisTick(2));
    }

    @Test
    void minimumLongTickIsNotMistakenForUnset() {
        // 用 Long.MIN_VALUE 当"没建过"的哨兵会与真实 tick 值撞车：传 MIN_VALUE 进来时
        // 判定认为"已建"，直接返回 null。这里断言它能正常建出形状。
        LazyRigs lazy = new LazyRigs(2, template());
        assertNotNull(lazy.rig(0, Long.MIN_VALUE, builder -> { }),
                "Long.MIN_VALUE 作为 tick 也必须正常重建");
        assertEquals(1, lazy.rebuilds());
    }

    @Test
    void valueSentinelsCannotShadowRealTicks() {
        // 值哨兵的老坑：用 MIN_VALUE 或 MIN_VALUE+1 表示"没建过"，那么把同一个值当 tick 传进来
        // 就会被误判为"已建"而返回 null。审查 B2 指出这只是把坑挪了个位置。
        // 现在用独立 boolean 表达"建过没有"，任何 long 都能作为 tick。
        long[] probes = {Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MAX_VALUE, -1, 0};
        for (long tick : probes) {
            LazyRigs lazy = new LazyRigs(1, template());
            assertNotNull(lazy.rig(0, tick, builder -> { }),
                    "tick=" + tick + " 必须能正常重建");
            assertEquals(1, lazy.rebuilds(), "tick=" + tick + " 应当重建一次");
            assertEquals(0, new LazyRigs(3, template()).builtThisTick(tick),
                    "从未构建时 builtThisTick 必须为 0");
        }
    }

    @Test
    void tickBudgetStaysBounded() {
        // 64 名玩家、8 发、每发 2 候选：一 tick 只需 16 次重建。
        LazyRigs lazy = new LazyRigs(64, template());

        // 必须先预热。冷代码测出来的数字会高 4 倍（实测 220 µs vs 稳定后约 70 µs），
        // 那是 JIT 尚未编译的假象，不是真实成本——这条也是本轮踩过的坑。
        for (int tick = 0; tick < 3000; tick++) {
            for (int slot = 0; slot < 16; slot++) {
                lazy.rig(slot, tick, builder -> builder.rotate("Head", 10, 0, 0));
            }
        }

        int rounds = 2000;
        long start = System.nanoTime();
        for (int tick = 3000; tick < 3000 + rounds; tick++) {
            for (int slot = 0; slot < 16; slot++) {
                lazy.rig(slot, tick, builder -> builder.rotate("Head", 10, 0, 0));
            }
        }
        double perTickMicros = (System.nanoTime() - start) / 1000.0 / rounds;
        System.out.printf("惰性重建实测：每 tick %.1f µs（%.3f%% tick，16 次重建）%n",
                perTickMicros, perTickMicros / 500.0);
        assertTrue(perTickMicros < 100.0,
                String.format("每 tick %.1f µs，超过 0.2%% tick 的预算（100 µs）", perTickMicros));
    }
}
