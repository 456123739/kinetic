package com.kinetic.client.model.locator;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kinetic.format.parser.pojo.model.Bone;
import com.kinetic.format.parser.pojo.model.Geometry;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 披风挂点必须落在原版位置：两肩之间，身后 {@code 2/16} 格。
 *
 * <p>原版 {@code PlayerModel} 把 {@code cloak} 部件放在 {@code (0,0,2)}（模型单位）并在绘制前再
 * {@code translate(0,0,0.125)}，合计身后 {@code 0.25} 格。KINETIC 的 {@code cape} 骨骼承担前半，
 * 原版部件自带的偏移承担后半，所以骨骼 pivot 必须是 {@code [0, 24, 2]}：
 * {@code 24} 单位是两肩高度（{@code 24/16 = 1.5} 格），{@code 2} 单位是身后 {@code 0.125} 格。
 *
 * <p>这条锁的是**数字**：模型 JSON 被误改（例如符号写反跑到身前）会立刻红。
 */
class CapeBonePositionTest {

    @Test
    void steveCapeBoneSitsAtVanillaAttachPoint() {
        assertCapeBone("2_steve");
    }

    @Test
    void alexCapeBoneSitsAtVanillaAttachPoint() {
        assertCapeBone("1_alex");
    }

    private static void assertCapeBone(String model) {
        Bone cape = null;
        for (Bone bone : bones(model)) {
            if ("cape".equals(bone.name)) {
                cape = bone;
            }
        }
        assertNotNull(cape, model + " 缺少 cape 骨骼（披风层会静默不渲染）");
        assertEquals("UpperBody", cape.parent, model + " 披风必须挂在躯干上，否则不随身体转动");
        assertEquals(0.0f, cape.pivot[0], 1.0e-4f, model + " 披风必须在正中");
        assertEquals(24.0f, cape.pivot[1], 1.0e-4f, model + " 披风必须挂在两肩高度（24 单位 = 1.5 格）");
        assertEquals(2.0f, cape.pivot[2], 1.0e-4f,
                model + " 披风必须在身后（+2 单位 = 0.125 格，与躯干背面同侧）");
    }

    private static java.util.List<Bone> bones(String model) {
        String path = "/assets/kinetic/builtin/misc/" + model + "/models/main.json";
        try (Reader reader = new InputStreamReader(
                CapeBonePositionTest.class.getResourceAsStream(path), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            return new Gson().fromJson(root.getAsJsonArray("minecraft:geometry").get(0),
                    Geometry.class).bones;
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + path, e);
        }
    }
}
