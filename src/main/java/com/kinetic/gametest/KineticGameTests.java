package com.kinetic.gametest;

import com.kinetic.Kinetic;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraftforge.gametest.GameTestHolder;

/**
 * 游戏内验证入口（Forge GameTest，跑在真实专用服务器里）。
 *
 * <p>为什么需要它：本机客户端起不来，单元测试又只能证明"纯逻辑自洽"。
 * GameTest 能生成实体、在服务器线程执行、断言结果——这是唯一能验证
 * "游戏内真的打得中"的手段。
 *
 * <p>本轮只验证**框架可用**：能拿到 level、能 spawn 实体、能读到它的 AABB。
 * 后续再加受击形状的断言。
 *
 * <p>TODO：本类目前位于 main 源集，会随发布 JAR 上线。稳定后应移到独立 gametest 源集。
 */
@GameTestHolder(Kinetic.MOD_ID)
public final class KineticGameTests {

    private KineticGameTests() {
    }

    /** 框架自检：服务器里能拿到 level 与实体。 */
    @GameTest(template = "empty")
    public static void serverCanSpawnAndReadEntity(GameTestHelper helper) {
        Pig pig = helper.spawn(EntityType.PIG, 1, 1, 1);
        helper.assertTrue(pig != null, "实体必须生成成功");
        helper.assertTrue(pig.getBoundingBox() != null, "实体必须有包围盒");
        double height = pig.getBoundingBox().maxY - pig.getBoundingBox().minY;
        helper.assertTrue(height > 0.5, "猪的包围盒高度应大于 0.5，实际 " + height);
        helper.succeed();
    }
}
