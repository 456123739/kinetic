package com.kinetic.selftest;

import com.kinetic.Kinetic;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 专用服务器启动自检。
 *
 * <p>为什么不用 GameTest：它依赖结构文件（{@code data/<ns>/structures/<类名>.<模板>.snbt}），
 * 试过三种路径都定位不到，继续试只是在猜一个没有文档保证的约定。而这里需要的东西
 * （真实 level、真实实体、真实 AABB、服务器线程）用启动事件全都能拿到，且零结构依赖。
 *
 * <p>开关：只有加了 {@code -Dkinetic.selftest=true} 才执行，正常开服不受影响。
 * 跑完可选自动关服（{@code -Dkinetic.selftest.exit=true}），避免测试服务器一直挂着。
 */
@Mod.EventBusSubscriber(modid = Kinetic.MOD_ID)
public final class ServerSelfTest {

    private ServerSelfTest() {
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        if (!Boolean.getBoolean("kinetic.selftest")) {
            return;
        }
        MinecraftServer server = event.getServer();
        int passed = 0;
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            failed += check("overworld 存在", level != null);
            if (level != null) {
                Pig pig = EntityType.PIG.create(level);
                failed += check("能创建实体", pig != null);
                if (pig != null) {
                    pig.moveTo(0.5, 100.0, 0.5, 0.0f, 0.0f);
                    AABB box = pig.getBoundingBox();
                    failed += check("实体有包围盒", box != null);
                    double h = box.maxY - box.minY;
                    failed += check("猪高约 0.9 格（实际 " + String.format("%.3f", h) + "）",
                            h > 0.5 && h < 1.5);
                    // 形状层与真实实体的接缝：形状查询能否在实体 AABB 内命中
                    failed += check("AABB 内有交点", box.clip(
                            new net.minecraft.world.phys.Vec3(0.5, 100.5, -2),
                            new net.minecraft.world.phys.Vec3(0.5, 100.5, 2)).isPresent());
                }
            }
            passed = 5 - failed;
        } catch (Throwable t) {
            log("异常：" + t);
            failed++;
        }
        log("PASS=" + passed + " FAIL=" + failed);
        if (Boolean.getBoolean("kinetic.selftest.exit")) {
            server.halt(false);
        }
    }

    private static int check(String what, boolean ok) {
        log((ok ? "PASS " : "FAIL ") + what);
        return ok ? 0 : 1;
    }

    private static void log(String message) {
        Kinetic.LOGGER.info("[KINETIC-SELFTEST] {}", message);
    }
}
