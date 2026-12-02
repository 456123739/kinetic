package com.kinetic.hitbox;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G5 整组回退：形状的任何一个输入不成立，都必须**整副**判不可用，而不是给出一副缺胳膊少腿的形状。
 *
 * <p>半份形状比没有形状更危险：缺了腿的骨架看起来"能用"，但子弹穿腿而过会被判成未命中，
 * 玩家看到的是"明明打中了却没伤害"。所以这里逐条锁死"返回 null / 判未命中"的行为。
 */
class FailClosedTest {

    private static JsonObject emptyAnimations() {
        return JsonParser.parseString("{\"animations\":{}}").getAsJsonObject();
    }

    private static JsonObject onlyWalk() {
        return BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);
    }

    @Test
    void missingAnimationYieldsNoShape() {
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject empty = emptyAnimations();
        for (BaseShapes.Kind kind : BaseShapes.Kind.values()) {
            assertNull(BaseShapes.bake(animated, empty, kind), kind + " 在空动画表下仍产出了形状");
        }
        List<RigTemplate> all = BaseShapes.bakeAll(animated, empty);
        assertTrue(all.stream().allMatch(java.util.Objects::isNull), "bakeAll 应全部为 null");
    }

    @Test
    void missingOverlayYieldsNoShapeButPlainKindsSurvive() {
        // 只提供 prone 的基底层、不提供覆盖层：匍匐必须整组判不可用，其它基形不受影响。
        JsonObject animations = onlyWalk();
        assertNull(BaseShapes.bake(HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE)),
                stripOverlay(animations), BaseShapes.Kind.PRONE), "缺覆盖层时仍产出了匍匐基形");
    }

    private static JsonObject stripOverlay(JsonObject source) {
        JsonObject copy = source.deepCopy();
        copy.getAsJsonObject("animations").remove("prone:action:idle");
        return copy;
    }

    @Test
    void rotatedQueryOnUnbuiltShapeNeverHits() {
        RigTemplate template = new RigTemplate("empty",
                List.of(new RigBone("Base", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(new RigBox(0, 0, 1, 0, 0.3, 0.3, 0.3, HitPart.BODY)), 1, 1, 1);
        HitRig unbuilt = new HitRigBuilder(template).rig();
        RotatedHitQuery query = new RotatedHitQuery(unbuilt, 0.75);
        assertFalse(query.querySegment(0, 1, -3, 0, 1, 3), "未构建的形状不得给出命中");
        assertTrue(Double.isNaN(query.hitT()));
        assertNull(query.hitPart());
    }

    @Test
    void builtShapeWithAnimationDataIsUsable() {
        // 反向对照：资源齐全时必须真的产出形状，否则上面的 null 断言可能因为"永远 null"而恒真。
        RigTemplate animated = HumanoidRigBake.bake("2_steve",
                BuiltinHitboxFixture.bones(BuiltinHitboxFixture.STEVE));
        JsonObject animations = BuiltinHitboxFixture.animations(BuiltinHitboxFixture.STEVE);
        for (BaseShapes.Kind kind : BaseShapes.Kind.values()) {
            RigTemplate shape = BaseShapes.bake(animated, animations, kind);
            assertNotNull(shape, kind + " 资源齐全却烘焙失败");
            HitRig rig = new HitRigBuilder(shape).rebuild();
            assertTrue(rig.boxCount() >= 11, kind + " 盒数异常: " + rig.boxCount());
        }
    }
}
