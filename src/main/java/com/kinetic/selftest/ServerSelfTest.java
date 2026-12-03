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
import com.kinetic.hitbox.BuiltinRig;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.RigTemplate;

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
        // 用环境变量而不是 JVM 参数：runServer 的 jvmArguments 在 ForgeGradle 里没传进去
        // （日志里搜不到 -Dkinetic.selftest，自检根本没执行）。环境变量由 run task 直接继承，
        // 不依赖构建脚本的配置是否生效。
        if (!enabled("KINETIC_SELFTEST", "kinetic.selftest")) {
            return;
        }
        MinecraftServer server = event.getServer();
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
                failed += hitShapeChecks();
                if (Boolean.getBoolean("kinetic.selftest.verbose")) {
                    log("（详细输出已开启）");
                }
            }
            if (false) {
                {
                }
            }
        } catch (Throwable t) {
            log("异常：" + t);
            failed++;
        }
        // 断言总数用静态计数，不能写死：早先写成 passed = 5 - failed，
        // 加了 8 条形状断言之后仍打印 PASS=5，看起来像"只跑了 5 条"。
        log("TOTAL=" + TOTAL + " FAIL=" + failed);
        if (enabled("KINETIC_SELFTEST_EXIT", "kinetic.selftest.exit")) {
            server.halt(false);
        }
    }

    /**
     * 受击形状在真实服务器环境里的行为。
     *
     * <p>这里用的是**内置模型烘焙出的静止姿态形状**，站原点、朝 +Z。断言三件事：
     * 正面打躯干命中 BODY、正面打头命中 HEAD、打偏 0.6 格落空。
     * 它证明形状层能在服务器 JVM 里正常构建与查询，不证明动画姿态——那是下一步。
     */
    private static int hitShapeChecks() {
        int failed = 0;
        RigTemplate template = BuiltinRig.baked();
        failed += check("能烘焙内置形状", template != null);
        if (template == null) {
            return failed;
        }
        HitRig rig = new HitRigBuilder(template).rebuild();
        failed += check("形状已标记可用", rig.isBuilt());
        failed += check("盒数 > 30（逐立方体，实际 " + rig.boxCount() + "）", rig.boxCount() > 30);

        // 从 -Z 方向朝 +Z 打；模型站在原点，身高约 2 格。
        boolean torso = rig.raycast(0, 1.0, -3, 0, 0, 1, 8);
        failed += check("正面打躯干命中", torso);
        failed += check("躯干命中分区是 BODY（实际 " + rig.hitPart() + "）",
                torso && rig.hitPart() == HitPart.BODY);

        boolean head = rig.raycast(0, 1.75, -3, 0, 0, 1, 8);
        failed += check("正面打头命中", head);
        failed += check("头部命中分区是 HEAD（实际 " + rig.hitPart() + "）",
                head && rig.hitPart() == HitPart.HEAD);

        boolean miss = rig.raycast(0.6, 1.0, -3, 0, 0, 1, 8);
        failed += check("打偏 0.6 格落空", !miss);
        return failed;
    }

    /** 系统属性或环境变量任一为真即启用。环境变量优先（run task 会继承）。 */
    private static boolean enabled(String envName, String propertyName) {
        String env = System.getenv(envName);
        if (env != null && !env.isEmpty() && !"0".equals(env) && !"false".equalsIgnoreCase(env)) {
            return true;
        }
        return Boolean.getBoolean(propertyName);
    }

    private static int TOTAL;

    private static int check(String what, boolean ok) {
        TOTAL++;
        log((ok ? "PASS " : "FAIL ") + what);
        return ok ? 0 : 1;
    }

    private static void log(String message) {
        Kinetic.LOGGER.info("[KINETIC-SELFTEST] {}", message);
    }
}
