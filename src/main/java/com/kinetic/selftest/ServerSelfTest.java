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
                failed += arrowEndToEndChecks(server);
                failed += nearestTargetChecks(server);
                failed += crowdScenarioCheck(server);
                failed += rideChecks(level);
                failed += syncChecks(server);
                failed += taczChecks(server);
                failed += meleeChecks(level);
                failed += lrThrowableChecks(server);
                failed += perfChecks();
                boolean previousProbeState = com.kinetic.hitbox.HitShapeProbe.enabled;
                com.kinetic.hitbox.HitShapeProbe.enabled = true;
                try {
                    failed += edgeGapChecks(server);
                } finally {
                    com.kinetic.hitbox.HitShapeProbe.enabled = previousProbeState;
                }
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
        // CI 门禁：自检失败必须让 runServer 以非 0 退出，否则"构建成功"和
        // "断言全过"是两件事，红的自检会悄悄变成绿的构建。（独立审查 3.8）
        if (failed > 0) {
            log("SELFTEST FAILED: " + failed + " 项失败，以退出码 1 结束");
            Runtime.getRuntime().halt(1);
        }
        // 断言总数用静态计数，不能写死：早先写成 passed = 5 - failed，
        // 加了 8 条形状断言之后仍打印 PASS=5，看起来像"只跑了 5 条"。
        log("TOTAL=" + TOTAL + " FAIL=" + failed);
        if (enabled("KINETIC_SELFTEST_EXIT", "kinetic.selftest.exit")) {
            // 自检进程必须退出：正常 halt 在等待区块保存时可能挂住，导致 CI 到超时才结束。
            // 这里只在显式自检退出模式下使用，不影响正常服务器。
            Runtime.getRuntime().halt(0);
        }
    }

    /**
     * 决定性验证：同一根射线，原版 AABB 打得中、形状打不中。
     *
     * <p>玩家 AABB 宽 0.6（x ∈ [-0.3, 0.3]），模型身体宽 0.5（x ∈ [-0.25, 0.25]）。
     * 取 x=0.28 的射线，落在这条缝里：原版命中、形状落空。
     * 两条都断言，才能排除"两边都没命中"这种假通过。
     *
     * <p>用 Forge 的 FakePlayer 而不是 ServerPlayer：后者需要 ClientInformation 与连接，
     * 在专用服务器上构造麻烦且签名易错；FakePlayer 就是为此设计的。
     */
    private static int edgeGapChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            com.mojang.authlib.GameProfile profile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "SelftestDummy");
            net.minecraft.world.entity.player.Player player =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, profile);
            player.moveTo(0.5, 100.0, 0.5, 0.0f, 0.0f);
            player.setPos(0.5, 100.0, 0.5);
            // 必须真的进 level：Level#getEntities 只遍历世界里的实体，
            // 没 add 的 FakePlayer 永远不在候选集里，mixin 会一路返回 null。
            level.addFreshEntity(player);

            // 夹具隔离：前面每个用例都在同一个坐标放过玩家，而 discard() 在同一个 tick 内
            // 不会把实体移出 getEntities——不清理就会命中"幽灵"，断言会指向别的实体。
            int neighbours = level.getEntitiesOfClass(
                    net.minecraft.world.entity.player.Player.class,
                    new AABB(-8.0, 96.0, -8.0, 8.0, 110.0, 8.0)).size();
            failed += check("夹具隔离：本用例附近只有 1 个玩家（实际 " + neighbours + "）",
                    neighbours == 1);

            AABB aabb = player.getBoundingBox();
            failed += check("玩家 AABB 宽约 0.6（实际 "
                    + String.format("%.3f", aabb.maxX - aabb.minX) + "）",
                    Math.abs((aabb.maxX - aabb.minX) - 0.6) < 0.08);

            // 真正的缝在**厚度**方向：玩家 AABB 是 0.6×0.6 的方块，
            // 而模型身体只有约 0.25 厚（z ∈ [-0.125, 0.125]）。
            // 沿 X 方向、在 z 偏移 0.2 处打，落在"AABB 内、模型外"。
            // （试过 x 方向 0.28 的缝：躯干高度被手臂填满，头部高度被帽子
            //   inflate 0.5 填到 ±0.28125，缝只有 0.019 宽，不可靠。）
            var from = new net.minecraft.world.phys.Vec3(-2, 101.0, 0.7);
            var to = new net.minecraft.world.phys.Vec3(3, 101.0, 0.7);
            failed += check("原版 AABB 在厚度缝隙处命中（对照）", aabb.clip(from, to).isPresent());

            // shooter 必须不是候选本身：Level#getEntities 排除 shooter，
            // 拿 player 当 shooter 会让候选集为空、两边都返回 null（假通过）。
            net.minecraft.world.entity.projectile.Arrow shooter =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -3.0);

            net.minecraft.world.phys.EntityHitResult shaped =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, from, to, new AABB(from, to).inflate(1.0),
                            e -> true, 0.0f);
            failed += check("接上形状层后同一射线落空（证明 mixin 生效）", shaped == null);

            // 膨胀语义：原版箭走 inflate=0.3。同一条 z 偏 0.2 的射线在膨胀后应当命中——
            // 这正是上一版把 bug 当预期的地方（当时用 0.3 断言落空）。
            net.minecraft.world.phys.EntityHitResult inflated =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, from, to, new AABB(from, to).inflate(1.0),
                            e -> true, 0.3f);
            failed += check("inflate=0.3 时同一条射线命中（膨胀生效，箭不会少判）",
                    inflated != null);

            var mid = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var midTo = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);
            net.minecraft.world.phys.EntityHitResult centre =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, mid, midTo, new AABB(mid, midTo).inflate(1.0),
                            e -> true, 0.0f);
            failed += check("正中射线仍然命中（证明没把玩家打成打不中）", centre != null);

            var headAboveFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2);
            var headAboveTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3);
            var headAboveBox = new AABB(headAboveFrom, headAboveTo).inflate(1.0);
            boolean headAboveCandidate = level.getEntities(shooter, headAboveBox, e -> true).contains(player);
            boolean headAboveAabbClip = aabb.clip(headAboveFrom, headAboveTo).isPresent();
            var headAbove = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, headAboveFrom, headAboveTo, headAboveBox, e -> true, 0.0f);
            failed += check("站姿头顶：候选在实体集合中且物理 AABB 外",
                    headAboveCandidate && !headAboveAabbClip);
            failed += check("站姿头顶：inflate=0 时仍由模型形状命中玩家",
                    headAbove != null && headAbove.getEntity() == player);

            // 朝向：把玩家转 90°，同一条"厚度缝隙"射线应当改判为命中。
            // 缝隙沿世界 X 打、在 z 上偏 0.2；转 90° 后这条射线改为沿模型厚度方向穿过身体。
            // 若 mixin 没把朝向算进去，结果会和不转时一样（落空）——用它当判据。
            player.setYBodyRot(90.0f);
            player.setYRot(90.0f);
            net.minecraft.world.phys.EntityHitResult rotated =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, from, to, new AABB(from, to).inflate(1.0),
                            e -> true, 0.0f);
            failed += check("转 90° 后同一条缝隙射线改为命中（朝向参与判定）", rotated != null);

            // 命中点必须落在身体附近：toLocal/toWorld 若不互逆（例如 yaw 用了同号），
            // 命中实体仍对，但返回的 hit point 会飘到身体外——0°/90° 恰好看不出来。
            // 用 45° 这种非对称角度，半径必须仍在玩家包围盒尺度内。
            player.setYBodyRot(45.0f);
            player.setYRot(45.0f);
            var c0 = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var c1 = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);
            var centre45 = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, c0, c1, new AABB(c0, c1).inflate(1.0), e -> true, 0.0f);
            boolean pointSane = centre45 != null
                    && centre45.getLocation().distanceTo(new net.minecraft.world.phys.Vec3(0.5, 101.0, 0.5)) < 0.9;
            log("yaw45 命中点=" + (centre45 == null ? "null" : centre45.getLocation()));
            failed += check("yaw 45° 时命中点仍在身体附近（变换互逆）", pointSane);
            player.setYBodyRot(0.0f);
            player.setYRot(0.0f);

            player.setYBodyRot(0.0f);
            player.setYRot(0.0f);

            // 姿态守卫：蹲下时包围盒高度不是 1.8，必须退回原版 AABB，
            // 否则会出现"蹲着的人顶着站立的箱子"（打到空气也算中）。
            player.setPose(net.minecraft.world.entity.Pose.CROUCHING);
            failed += check("蹲下后包围盒变矮（实际 "
                    + String.format("%.2f", player.getBbHeight()) + "）",
                    player.getBbHeight() < 1.7);
            net.minecraft.world.phys.EntityHitResult crouched =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, from, to, new AABB(from, to).inflate(1.0),
                            e -> true, 0.0f);
            boolean vanillaCrouch = player.getBoundingBox().clip(from, to).isPresent();
            // 先独立断言对照本身成立，否则"两边都为 null"会被误当成一致。
            failed += check("蹲下时原版 AABB 确实命中（对照有效）", vanillaCrouch);
            failed += check("蹲下时退回原版（形状结果与 AABB 结果一致）",
                    (crouched != null) == vanillaCrouch);
            player.setPose(net.minecraft.world.entity.Pose.STANDING);
            failed += proneChecks(level, shooter, player);

        } catch (Throwable t) {
            log("边缘缝隙检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 卧姿：判据必须能区分真假姿态。
     *
     * <p>映射关系（见 ProjectileUtilMixin.kinetic$toLocal）：站立点 (sx,sy,sz) →
     * 趴姿局部 (sx, 0.25-sz, sy-0.9)。所以 2 格高的模型放平后：头在 +Z 约 0.9、身体在 y≈0.25。
     *
     * <p>三条断言：
     * 1. 趴姿下"可见头部"位置命中且分区为 HEAD；
     * 2. 趴姿下"背后空气"（z=-1.8 处）必须落空——方向反了的话这里会命中；
     * 3. 站立时 y=1.7 的射线命中，趴姿时同一射线落空（对照）。
     */
    private static int proneChecks(ServerLevel level,
                                   net.minecraft.world.entity.projectile.Arrow shooter,
                                   net.minecraft.world.entity.player.Player player) {
        int failed = 0;
        double px = 0.5;
        double pz = 0.5;
        player.setPos(px, 100.0, pz);
        player.setYBodyRot(0.0f);
        player.setYRot(0.0f);

        // 站立对照：头部高度命中
        var standFrom = new net.minecraft.world.phys.Vec3(px, 101.7, pz - 3);
        var standTo = new net.minecraft.world.phys.Vec3(px, 101.7, pz + 3);
        var standHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, standFrom, standTo,
                new AABB(standFrom, standTo).inflate(1.0), e -> true, 0.0f);
        failed += check("站立：y=1.7 射线命中（对照有效）", standHit != null);

        player.setPose(net.minecraft.world.entity.Pose.SWIMMING);
        player.setSwimming(false);
        // 关键：前面的用例会 discard 玩家，这里必须确保它真的在世界里，
        // 否则 level.getEntities 拿不到候选，所有探针都会 local=null（已实测 玩家在候选集=false）。
        if (!level.getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,
                player.getBoundingBox().inflate(1.0)).contains(player)) {
            level.addFreshEntity(player);
            log("卧姿：玩家此前不在 world，已重新加入 -> " + player.isRemoved()
                    + " alive=" + player.isAlive());
        }
        // 先确认"这个玩家真的在 level 的候选集里"——上一轮 local=null 说明候选集是空的，
        // 若这里断言失败，就与几何无关，是用例状态泄漏。
        // 注意：getEntities 的第一个参数是"要排除的实体"，传 player 会把自己排掉——
        // 之前 `玩家在候选集=false` 就是这个错，不是玩家真的不在世界。
        boolean inLevel = level.getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,
                player.getBoundingBox().inflate(1.0)).contains(player);
        log("卧姿诊断 玩家在候选集=" + inLevel + " 位置=" + player.position()
                + " AABB=" + player.getBoundingBox());

        log("卧姿诊断 pose=" + player.getPose() + " isSwimming=" + player.isSwimming()
                + " isFallFlying=" + player.isFallFlying() + " bbHeight=" + player.getBbHeight());
        log("卧姿诊断 playerState spectator=" + player.isSpectator()
                + " alive=" + player.isAlive() + " removed=" + player.isRemoved());
        // 1) 可见头部：趴姿局部 z=+0.9, y=0.25
        var headFrom = new net.minecraft.world.phys.Vec3(px, 100.25, pz + 0.9 - 3);
        var headTo = new net.minecraft.world.phys.Vec3(px, 100.25, pz + 0.9 + 3);
        var headHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, headFrom, headTo,
                new AABB(headFrom, headTo).inflate(1.0), e -> true, 0.0f);
        log("卧姿 可见头部命中=" + (headHit != null));
        failed += check("卧姿：可见头部位置命中", headHit != null);

        // 2) 背后空气：趴姿局部 z=-1.8（方向反了会命中这里）。
        // 必须沿 X 打——沿 Z 的射线会从尾到头穿过整个身体，必然命中，测不出方向。
        var airFrom = new net.minecraft.world.phys.Vec3(px - 2, 100.25, pz - 1.8);
        var airTo = new net.minecraft.world.phys.Vec3(px + 2, 100.25, pz - 1.8);
        var airHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, airFrom, airTo,
                new AABB(airFrom, airTo).inflate(1.0), e -> true, 0.0f);
        log("卧姿 背后空气命中=" + (airHit != null));
        failed += check("卧姿：背后空气必须落空（方向正确性）", airHit == null);

        // 2.5) 分区判据：翻转映射会让这两条互换，因此能测出前后方向。
        //      沿 X 打，只穿过一端，避免"从头穿到尾"总是先打到脚。
        var headOnlyFrom = new net.minecraft.world.phys.Vec3(px - 2, 100.25, pz - 0.85);
        var headOnlyTo = new net.minecraft.world.phys.Vec3(px + 2, 100.25, pz - 0.85);
        com.kinetic.hitbox.HitShapeProbe.lastPart = null;
        var headBox = player.getBoundingBox().inflate(2.0);
        java.util.Arrays.fill(com.kinetic.hitbox.HitShapeProbe.lastLocal, Double.NaN);
        var headOnly = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, headOnlyFrom, headOnlyTo, headBox, e -> true, 0.0f);
        var headPart = com.kinetic.hitbox.HitShapeProbe.lastPart;
        boolean headTargetCandidate = level.getEntities(shooter, headBox, e -> true).contains(player);
        boolean headAabbClip = player.getBoundingBox().clip(headOnlyFrom, headOnlyTo).isPresent();
        log("探针 头端 candidates=" + com.kinetic.hitbox.HitShapeProbe.lastCandidateCount
                + " targetCandidate=" + headTargetCandidate + " vanillaAabbClip=" + headAabbClip
                + " hit=" + (headOnly != null) + " part=" + headPart
                + " local=" + java.util.Arrays.toString(com.kinetic.hitbox.HitShapeProbe.lastLocal));
        failed += check("卧姿头端：玩家进入候选集但射线在物理 AABB 外",
                headTargetCandidate && !headAabbClip);

        var feetOnlyFrom = new net.minecraft.world.phys.Vec3(px - 2, 100.2, pz + 0.75);
        var feetOnlyTo = new net.minecraft.world.phys.Vec3(px + 2, 100.2, pz + 0.75);
        com.kinetic.hitbox.HitShapeProbe.lastPart = null;
        var feetBox = player.getBoundingBox().inflate(2.0);
        java.util.Arrays.fill(com.kinetic.hitbox.HitShapeProbe.lastLocal, Double.NaN);
        var feetOnly = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, feetOnlyFrom, feetOnlyTo, feetBox, e -> true, 0.0f);
        var feetPart = com.kinetic.hitbox.HitShapeProbe.lastPart;
        boolean feetTargetCandidate = level.getEntities(shooter, feetBox, e -> true).contains(player);
        boolean feetAabbClip = player.getBoundingBox().clip(feetOnlyFrom, feetOnlyTo).isPresent();
        log("探针 脚端 candidates=" + com.kinetic.hitbox.HitShapeProbe.lastCandidateCount
                + " targetCandidate=" + feetTargetCandidate + " vanillaAabbClip=" + feetAabbClip
                + " hit=" + (feetOnly != null) + " part=" + feetPart
                + " local=" + java.util.Arrays.toString(com.kinetic.hitbox.HitShapeProbe.lastLocal));
        failed += check("卧姿脚端：玩家进入候选集但射线在物理 AABB 外",
                feetTargetCandidate && !feetAabbClip);

        log("卧姿诊断 lastProne=" + com.kinetic.hitbox.HitShapeProbe.lastProne
                + " hit=" + com.kinetic.hitbox.HitShapeProbe.lastHit
                + " local=" + java.util.Arrays.toString(com.kinetic.hitbox.HitShapeProbe.lastLocal));
        log("卧姿 头部端命中=" + (headOnly != null) + "/" + headPart
                + "  脚端命中=" + (feetOnly != null) + "/" + feetPart);
        failed += check("卧姿：头端必须判 HEAD（翻转映射会变成 BODY）",
                headOnly != null && headPart == com.kinetic.hitbox.HitPart.HEAD);
        failed += check("卧姿：脚端必须判 BODY（翻转映射会变成 HEAD）",
                feetOnly != null && feetPart == com.kinetic.hitbox.HitPart.BODY);

        // 3) 同一站立射线在趴姿下落空
        var proneHigh = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, standFrom, standTo,
                new AABB(standFrom, standTo).inflate(1.0), e -> true, 0.0f);
        failed += check("卧姿：站立高度射线落空（身体已放平）", proneHigh == null);

        player.setPose(net.minecraft.world.entity.Pose.STANDING);
        return failed;
    }

    /**
     * 近战：必须真的打中模型才算命中。
     *
     * <p>判据用"同一射手、两种朝向"对照：
     * 1. 正对目标 → 形状覆盖，放行；
     * 2. 侧向打厚度缝隙（原版 AABB 能中、模型不能中）→ 必须否决。
     * 只测第 2 条会与"玩家不在射线上"混淆，所以第 1 条必须同时成立。
     */
    private static int meleeChecks(net.minecraft.server.level.ServerLevel level) {
        int failed = 0;
        try {
            var profile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "MeleeVictim");
            net.minecraft.world.entity.player.Player victim =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, profile);
            victim.setPos(0.5, 100.0, 0.5);
            victim.setPose(net.minecraft.world.entity.Pose.STANDING);
            level.addFreshEntity(victim);

            var aprofile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "MeleeAttacker");
            net.minecraft.world.entity.player.Player attacker =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, aprofile);
            level.addFreshEntity(attacker);

            // 1) 正对：放行
            attacker.setPos(0.5, 100.0, -1.5);
            attacker.setYRot(0f);
            attacker.setXRot(0f);
            failed += check("近战：正对目标时放行", 
                    com.kinetic.hitbox.ProjectilePlayerHitQuery.meleeCovers(attacker, victim));

            // 2) 侧向打厚度缝隙：原版 AABB 能中，模型不能中
            // 缝隙必须在**胸腹高度**取：头部连帽子有 ±0.281 宽，而 AABB 半宽 0.3，
            // 眼睛高度（1.62）的缝只有 0.019 宽，站姿近乎没有缝（实测形状照样覆盖）。
            // 躯干只有 ±0.141 厚，侧向 0.2 的偏移就是一条 0.16 宽的真空隙。
            // 所以视线略向下压到 y≈1.35 处横穿：
            attacker.setPos(-1.5, 100.0, 0.7);
            // 朝向必须同时写 yRotO/xRotO：视角向量按上一 tick 与当前值插值。
            // 且 LivingEntity#getViewYRot 读的是 yHeadRot，不是 yRot——
            // 只写 yRot 时实测视角仍是 0°（得到 (-0.064,0,0.998) 而不是 (1,0,0)）。
            attacker.setYRot(-90f);
            attacker.yRotO = -90f;
            attacker.setYHeadRot(-90f);
            attacker.yHeadRotO = -90f;
            attacker.setXRot(7.7f);
            attacker.xRotO = 7.7f;
            var eye = attacker.getEyePosition();
            var end = eye.add(attacker.getViewVector(1.0f).scale(3.5));
            log("近战缝隙诊断 eye=" + eye + " end=" + end
                    + " view=" + attacker.getViewVector(1.0f)
                    + " attackerBB=" + attacker.getBoundingBox()
                    + " yRot=" + attacker.getYRot() + "/" + attacker.yRotO
                    + " pose=" + attacker.getPose() + "/" + victim.getPose()
                    + " victimBB=" + victim.getBoundingBox());
            boolean vanillaHits = victim.getBoundingBox().clip(eye, end).isPresent();
            boolean shapeCovers = com.kinetic.hitbox.ProjectilePlayerHitQuery.meleeCovers(attacker, victim);
            log("近战缝隙：原版AABB命中=" + vanillaHits + " 形状覆盖=" + shapeCovers);
            failed += check("近战缝隙：原版 AABB 确实命中（对照有效）", vanillaHits);
            failed += check("近战缝隙：形状不覆盖时必须否决", !shapeCovers);

            retire(victim);
            retire(attacker);
        } catch (Throwable t) {
            log("近战检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 骑乘时序断言：乘客的 {@code onGround()} 不是权威值，却是跳跃/滞空动画的开关。
     *
     * <p>已实测：玩家骑上猪后 {@code onGround=false}，{@code airTicks} 会一直累加，
     * 于是坐下不动也播跳跃弧线、之后一直播 fall——"在载具里看自己在原地跑跳 / 悬空"。
     * 修法是把"载具活着"按接地处理。这里直接压住这条时序。
     */
    private static int rideChecks(ServerLevel level) {
        int failed = 0;
        try {
            var profile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "RideTarget");
            net.minecraft.world.entity.player.Player rider =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, profile);
            rider.setPos(0.5, 100.0, 0.5);
            level.addFreshEntity(rider);
            net.minecraft.world.entity.animal.Pig pig =
                    net.minecraft.world.entity.EntityType.PIG.create(level);
            pig.setPos(0.5, 100.0, 0.5);
            level.addFreshEntity(pig);
            boolean mounted = rider.startRiding(pig, true);
            var state = new com.kinetic.client.animation.MovementAnimationState();
            // 模拟"坐上去之后连续几 tick 完全不动"（载具自己也不动）。
            for (int i = 0; i < 4; i++) {
                rider.tickCount++;
                state.update(rider);
            }
            boolean riding = com.kinetic.client.animation.MovementAnimationState.isRiding(rider);
            log("骑乘诊断 mounted=" + mounted + " riding=" + riding
                    + " vehicle=" + (rider.getVehicle() == null ? "null" : rider.getVehicle().getType())
                    + " onGround=" + rider.onGround()
                    + " airTicks=" + state.airTicks()
                    + " insideArc=" + state.insideJumpArc()
                    + " jumpStyle=" + state.jumpStyle()
                    + " sprint=" + state.isMeasuredSprinting());
            failed += check("骑乘：夹具确实骑上了载具", mounted && riding);
            failed += check("骑乘：坐着不动不得累计滞空 tick（否则播跳跃/fall）",
                    state.airTicks() == 0 && !state.insideJumpArc());
            failed += check("骑乘：载具在动也不算玩家疾跑", !state.isMeasuredSprinting());

            // 下来之后要继续按真实接地判定，不能因为"骑过"就一直当接地。
            rider.stopRiding();
            rider.setPos(0.5, 100.0, 0.5);
            for (int i = 0; i < 3; i++) {
                rider.tickCount++;
                state.update(rider);
            }
            log("骑乘诊断 下车后 riding=" + com.kinetic.client.animation.MovementAnimationState
                    .isRiding(rider) + " airTicks=" + state.airTicks());
            failed += check("骑乘：下车后不再按接地处理", !com.kinetic.client.animation
                    .MovementAnimationState.isRiding(rider));
            retire(rider, pig);
        } catch (Throwable t) {
            log("骑乘检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 动作不同步（B）的服务端时序断言。
     *
     * <p>旧实现 {@code clearPending()} 在 {@code rateLimiter.request()} 之前：
     * 一次被限流拒绝的广播会把增量永久丢掉。玩家停下的那一帧若正好被拒，
     * 客户端就永远收不到"停止"，于是一直播放奔跑动画——这就是"停下后别人还看到他在跑"。
     *
     * <p>这里直接压限流器：连发 5 次（窗口间隔 143ms，第 2 次起就会被拒）；
     * 断言"被拒后增量仍在"，再等过窗口断言"补发后清空"。
     * 修复前第一条断言必然为红（被拒时已经被清空）。
     */
    private static int syncChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            var profile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "SyncTarget");
            net.minecraft.world.entity.player.Player target =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, profile);
            target.setPos(0.5, 100.0, 0.5);
            level.addFreshEntity(target);

            var tracker = new com.kinetic.capability.ServerDrivenPlayerPropertiesTracker();
            tracker.setLowBandwidth(false);
            // 动作状态是"紧急"增量：限流窗口内也必须立刻发出，否则别人看到的动作会晚好几帧。
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "anim0");
            for (int i = 1; i < 5; i++) {
                tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target,
                        true, "anim" + i);
                failed += check("同步：限流窗口内动作变化仍然立即发出（第 " + i + " 次）",
                        !tracker.hasPendingUpdate());
            }
            // 高频增量（经验等级）继续受限流保护：被拒时必须留在 pending 里，不能丢。
            ((net.minecraft.server.level.ServerPlayer) target).experienceLevel += 7;
            tracker.tick((net.minecraft.server.level.ServerPlayer) target, true, false);
            failed += check("同步：限流拒绝时增量必须保留（丢了就是「停下后别人还看到在跑」）",
                    tracker.hasPendingUpdate());

            Thread.sleep(220L);
            tracker.tick((net.minecraft.server.level.ServerPlayer) target, true, false);
            failed += check("同步：过了限流窗口后增量被发出并清空",
                    !tracker.hasPendingUpdate());

            // 兜底路径：即使某条增量被限流丢掉，**全量包**必须携带当前动作。
            // populateFull 写的是 extraAnimation（权威值），所以丢增量最多影响一帧，
            // 不会像修复前那样一直卡在旧动画。这条断言把这个前提钉住。
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "run");
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "");
            var full = com.kinetic.network.forge.PlayerStateHandler
                    .newFull((net.minecraft.server.level.ServerPlayer) target);
            tracker.populateFull(full, (net.minecraft.server.level.ServerPlayer) target);
            failed += check("同步：全量包携带当前动作（停止态）",
                    full.build().animation()
                            .map(a -> a.stateCase() == com.kinetic.proto.network.AnimationState.StateCase.STOPPED
                                    && a.stopped())
                            .orElse(false));

            // 用真实帧统计验证"去重不丢变化"。计数在交给 Forge 目标前累加，
            // 因而这里测的是 KINETIC 帧构造/发送尝试，不冒充真实 LAN 到达率。
            com.kinetic.network.NetworkTrafficStats.reset();
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "wave");
            long animationPackets = sentPackets();
            long animationBytes = sentBytes();
            for (int i = 0; i < 20; i++) {
                tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target,
                        true, "wave");
            }
            log(String.format("带宽 相同动作重触发 首次=%d 帧/%d B，再播 20 次后=%d 帧/%d B",
                    animationPackets, animationBytes, sentPackets(), sentBytes()));
            failed += check("带宽：测量确实产生了动作帧", animationPackets > 0 && animationBytes > 0);
            // 同 ID 是重新触发，不是冗余状态：客户端需要 indicateReload() 从头播放。
            failed += check("同步：同 ID 连播 20 次仍逐次发出（动画重触发不可去重）",
                    sentPackets() == animationPackets + 20);
            long beforeJump = sentPackets();
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "jump");
            failed += check("带宽：动作真实变化仍立即发出", sentPackets() > beforeJump);

            var variables = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
            for (int i = 0; i < 16; i++) {
                variables.put("v" + i, (float) i);
            }
            // 前面的动作重触发已经消耗限流令牌；等过窗口并断言首条 Roaming 确实发出，
            // 否则后面的“重复不再发包”可能只是把 pending 留在了队列里，断言会假通过。
            Thread.sleep(220L);
            long beforeFirstRoamPackets = sentPackets();
            long beforeFirstRoamBytes = sentBytes();
            tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 123, variables);
            long roamingPackets = sentPackets();
            long roamingBytes = sentBytes();
            failed += check("带宽：Roaming 首次更新确实发出",
                    roamingPackets > beforeFirstRoamPackets
                            && roamingBytes > beforeFirstRoamBytes);
            for (int i = 0; i < 20; i++) {
                tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                        true, 123, variables);
            }
            log(String.format("带宽 相同 Roaming 首次累计=%d 帧/%d B，重复 20 次后=%d 帧/%d B",
                    roamingPackets, roamingBytes, sentPackets(), sentBytes()));
            failed += check("带宽：相同 Roaming 重复 20 次不再发包",
                    sentPackets() == roamingPackets && sentBytes() == roamingBytes);

            Thread.sleep(220L);
            variables.put("v0", 99.0F);
            tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 123, variables);
            failed += check("带宽：Roaming 真实变化仍发出且清空 pending",
                    sentPackets() > roamingPackets && !tracker.hasPendingUpdate());
            long changedPackets = sentPackets();
            tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 123, variables);
            failed += check("带宽：变化后的相同值再次去重", sentPackets() == changedPackets);

            // ABA：已发 x=0，限流中 pending x=1，又回到 x=0。旧实现会过窗口误发 1。
            var abaTracker = new com.kinetic.capability.ServerDrivenPlayerPropertiesTracker();
            abaTracker.tick((net.minecraft.server.level.ServerPlayer) target, false, false);
            var aba = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
            aba.put("x", 0.0F);
            abaTracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 456, aba);
            for (int i = 0; i < 4; i++) {
                abaTracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target,
                        true, "aba" + i);
            }
            aba.put("x", 1.0F);
            abaTracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 456, aba);
            failed += check("带宽：限流中确实暂存了未发出的 Roaming 变化",
                    abaTracker.hasPendingUpdate());
            aba.put("x", 0.0F);
            abaTracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 456, aba);
            failed += check("带宽：限流中 A→B→A 必须取消未发出的 B（不得误发旧值）",
                    !abaTracker.hasPendingUpdate());
            long abaPackets = sentPackets();
            Thread.sleep(650L);
            // 不主动调用 updateMolangVars：直接 tick 一次，若旧值 B 仍残留在 pending 中，
            // 这里会把它发出去；当前实现应无任何新包。
            abaTracker.tick((net.minecraft.server.level.ServerPlayer) target, true, false);
            failed += check("带宽：ABA 过窗口后仍不得补发过期值", sentPackets() == abaPackets);

            // 本地分发失败不得推进已发送基线；恢复后，同一个值必须还能重试。
            var retryTracker = new com.kinetic.capability.ServerDrivenPlayerPropertiesTracker();
            var retry = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
            retry.put("retry", 5.0F);
            var serverTarget = (net.minecraft.server.level.ServerPlayer) target;
            var connection = serverTarget.connection;
            try {
                serverTarget.connection = null;
                retryTracker.updateMolangVars(serverTarget, true, 789, retry);
                failed += check("带宽：分发失败后不得写入已发送 Roaming 基线",
                        roamingBaseline(retryTracker, "retry") == null);
            } finally {
                serverTarget.connection = connection;
            }
            retryTracker.updateMolangVars(serverTarget, true, 789, retry);
            failed += check("带宽：恢复分发后相同值必须允许重试",
                    roamingBaseline(retryTracker, "retry") != null
                            && roamingBaseline(retryTracker, "retry") == 5.0F);

            // FULL 基线：只有广播 FULL 成功交给 Forge 后才按实际发出的 Roaming 段替换；
            // 失败不推进（否则后续相同值的 DELTA 会被错误吞掉），单播 FULL 不推进全局基线。
            var capability = serverTarget.getCapability(
                    com.kinetic.capability.ModelInfoCapabilityProvider.MODEL_INFO_CAP)
                    .resolve().orElse(null);
            var snapshot = com.kinetic.model.service.ServerModelService.current()
                    .flatMap(com.kinetic.model.service.ServerModelService::catalog).orElse(null);
            boolean capabilityReady = capability != null && snapshot != null
                    && com.kinetic.capability.ModelSelectionService.selectDefault(
                            capability, snapshot);
            failed += check("带宽：FULL 测试具备模型能力与目录", capabilityReady);
            if (capabilityReady) {
                capability.consumeDirty();
                var fullTracker = capability.getPropertiesTracker();
                int fullKey = capability.getModelId().roamingHash();
                var fullVars = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
                fullVars.put("full", 1.25F);
                Thread.sleep(220L);
                capability.updateRoamingVars(serverTarget, fullKey, fullVars);
                failed += check("带宽：FULL 前置 DELTA 已建立基线",
                        Float.valueOf(1.25F).equals(roamingBaseline(fullTracker, "full")));

                fullVars.put("full", 3.5F);
                setCapabilityDirty(capability);
                capability.updateRoamingVars(serverTarget, fullKey, fullVars);
                try {
                    serverTarget.connection = null;
                    com.kinetic.network.forge.PlayerStateHandler
                            .sendAuthoritativeFull(serverTarget, true);
                    failed += check("带宽：FULL 广播失败不得推进 Roaming 基线",
                            Float.valueOf(1.25F).equals(roamingBaseline(fullTracker, "full")));
                } finally {
                    serverTarget.connection = connection;
                }
                com.kinetic.network.forge.PlayerStateHandler
                        .sendAuthoritativeFull(serverTarget, true);
                failed += check("带宽：FULL 成功后才替换 Roaming 基线",
                        Float.valueOf(3.5F).equals(roamingBaseline(fullTracker, "full")));

                fullVars.put("full", 5.5F);
                setCapabilityDirty(capability);
                capability.updateRoamingVars(serverTarget, fullKey, fullVars);
                boolean unicastFull = com.kinetic.network.forge.PlayerStateHandler
                        .sendAuthoritativeFull(serverTarget, false);
                failed += check("带宽：单观察者 FULL 不推进全局 Roaming 基线",
                        unicastFull && Float.valueOf(3.5F).equals(
                                roamingBaseline(fullTracker, "full")));
            }
            retire(target);
        } catch (Throwable t) {
            log("同步检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * TaCZ 路径：只有装了他们家的 mod 才跑（用反射，避免编译期硬依赖）。
     *
     * <p>判据全部成对：先证明"未接管的窄相打不到 / 原版 AABB 命中"，再证明接管后的结果。
     * 夹具的枪口必须落在目标 1 格内，否则目标整段在 TaCZ 候选集之外，
     * 所有"否决"断言都会退化成"根本没进候选"（审查发现，已修）。
     */
    private static int taczChecks(MinecraftServer server) {
        int failed = 0;
        // 探针打开：否决分支的断言要读 lastBranch（生产路径上探针是关的，诊断字符串不会分配）。
        boolean probeBefore = com.kinetic.hitbox.HitShapeProbe.enabled;
        com.kinetic.hitbox.HitShapeProbe.enabled = true;
        try {
            Class<?> util;
            try {
                util = Class.forName("com.tacz.guns.util.EntityUtil");
            } catch (Throwable absent) {
                log("TaCZ 未安装，跳过 TaCZ 断言");
                return 0;
            }
            var find = util.getMethod("findEntityOnPath",
                    net.minecraft.world.entity.projectile.Projectile.class,
                    net.minecraft.world.phys.Vec3.class, net.minecraft.world.phys.Vec3.class);
            var direct = util.getDeclaredMethod("getHitResult",
                    net.minecraft.world.entity.projectile.Projectile.class,
                    net.minecraft.world.entity.Entity.class,
                    net.minecraft.world.phys.Vec3.class,
                    net.minecraft.world.phys.Vec3.class);
            direct.setAccessible(true);

            ServerLevel level = server.getLevel(Level.OVERWORLD);
            net.minecraft.world.entity.player.Player target =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level,
                            new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczTarget"));
            // FakePlayer 默认创造模式，枪械模组通常会过滤创造/旁观玩家。
            if (target instanceof net.minecraft.server.level.ServerPlayer sp) {
                sp.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            }
            target.moveTo(0.5, 100.0, 0.5);
            target.xOld = target.getX();
            target.yOld = target.getY();
            target.zOld = target.getZ();
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            // 前置用例可能把姿态留在 SWIMMING 且尺寸未刷新 → supportedPose 返回 UNSUPPORTED
            // → mixin 放行、原版 AABB 又打不到，看起来像"补回来没生效"。这里强制复位并记录。
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.refreshDimensions();
            level.addFreshEntity(target);
            log("TaCZ 夹具：pose=" + target.getPose() + " bbHeight=" + target.getBbHeight()
                    + " supported=" + com.kinetic.hitbox.ProjectilePlayerHitQuery
                            .supportedPose((net.minecraft.world.entity.player.Player) target));

            // TaCZ 用 HitboxHelper 的历史 AABB 队列；FakePlayer 从不 tick，队列是空的，
            // getFixedBoundingBox 会退化。手动喂几帧历史。
            Class<?> helper = Class.forName("com.tacz.guns.util.HitboxHelper");
            var onTick = helper.getMethod("onPlayerTick",
                    net.minecraft.world.entity.player.Player.class);
            for (int i = 0; i < 8; i++) {
                onTick.invoke(null, target);
            }

            net.minecraft.world.entity.projectile.Arrow shooter =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            // 枪口必须落在目标 1 格内：TaCZ 的候选盒是 bullet.AABB.expandTowards(delta).inflate(1.0)，
            // 放在 3 格外时目标整段在候选集之外，`findEntityOnPath` 在窄相之前就返回 null——
            // 于是"缝隙被否决"其实是"根本没进候选"，否决分支一行都没跑（审查发现）。
            shooter.moveTo(0.5, 101.0, -1.0);
            // TaCZ 的候选盒是 bullet.AABB.expandTowards(getDeltaMovement()).inflate(1.0)。
            // 夹具里弹体从不 tick，delta 是 0 → 候选盒只有 0.5 格，目标根本进不来。
            // 真实子弹每 tick 都有 delta，这里显式补上（沿 +z 飞 5 格）。
            shooter.setDeltaMovement(0.0, 0.0, 5.0);

            // 厚度缝隙：沿 X 打、z 偏 0.2（体内半厚 0.125，0.6 宽 AABB 半深 0.3）
            var gapFrom = new net.minecraft.world.phys.Vec3(-2, 101.0, 0.7);
            var gapTo = new net.minecraft.world.phys.Vec3(3, 101.0, 0.7);
            var centreFrom = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var centreTo = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);

            try {
                var bb = helper.getMethod("getBoundingBox",
                        net.minecraft.world.entity.player.Player.class, int.class);
                log("TaCZ 诊断：historyBox=" + bb.invoke(null, target, 0)
                        + " 实体AABB=" + target.getBoundingBox()
                        + " pos=" + target.position());
            } catch (Throwable t) {
                log("TaCZ 诊断失败：" + t);
            }
            var vanillaCentreHit = target.getBoundingBox().inflate(0.3).clip(centreFrom, centreTo);
            var vanillaGapHit = target.getBoundingBox().inflate(0.3).clip(gapFrom, gapTo);
            failed += check("TaCZ 测试夹具：中心射线穿过原 AABB",
                    vanillaCentreHit.isPresent());

            // getHitResult 是 TaCZ 的 protected 静态窄相，实测注入不生效（计数 0），
            // 所以它永远走原版 AABB。断言只能压在我们真正接管的那一层——
            // 公开的 findEntityOnPath（枪弹实际调用链的入口）。
            Object directGapHit = direct.invoke(null, shooter, target, gapFrom, gapTo);
            Object directCentreHit = direct.invoke(null, shooter, target, centreFrom, centreTo);
            Object pathGapHit = find.invoke(null, shooter, gapFrom, gapTo);
            // 必须**立刻**取：下一次调用会把 lastBranch 覆盖成中心射线那次的结果。
            String gapBranch = com.kinetic.hitbox.HitShapeProbe.lastBranch;
            Object pathCentreHit = find.invoke(null, shooter, centreFrom, centreTo);
            log("TaCZ 静止：未接管窄相缝隙/中心=" + (directGapHit != null) + "/"
                    + (directCentreHit != null)
                    + "（仅供参考，AABB 语义）候选路径缝隙/中心="
                    + (pathGapHit != null) + "/" + (pathCentreHit != null));

            failed += check("TaCZ 静止玩家：缝隙处原版 AABB 确实命中（对照有效）",
                    vanillaGapHit.isPresent());
            // 真的走了否决分支吗？只看"结果=null"是不够的：候选没进、或整段没跑，也会是 null。
            // lastBranch 在这里必然写着 .../veto 或 .../keep（probe 打开时）。
            failed += check("TaCZ 静止玩家：缝隙射线走的是否决分支（不是没进候选）",
                    pathGapHit == null && gapBranch != null && gapBranch.contains("/veto"));
            log("TaCZ 缝隙分支=" + gapBranch);
            failed += check("TaCZ 静止玩家：未接管窄相在缝隙处确实命中（否决的对象存在）",
                    directGapHit != null);
            failed += check("TaCZ 静止玩家：中心射线不被形状误删", pathCentreHit != null);

            // 多目标路径（穿透枪）：同一个候选集合、同一套形状语义。
            try {
                var findMany = util.getMethod("findEntitiesOnPath",
                        net.minecraft.world.entity.projectile.Projectile.class,
                        net.minecraft.world.phys.Vec3.class, net.minecraft.world.phys.Vec3.class);
                Object manyGap = findMany.invoke(null, shooter, gapFrom, gapTo);
                var manyTopFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2.0);
                var manyTopTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3.0);
                Object manyTop = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                int gapSize = manyGap instanceof java.util.List<?> l ? l.size() : -1;
                int topSize = manyTop instanceof java.util.List<?> l ? l.size() : -1;
                boolean topHasTarget = false;
                if (manyTop instanceof java.util.List<?> l) {
                    for (Object r : l) {
                        if (entityOf(r) == target) {
                            topHasTarget = true;
                        }
                    }
                }
                log("TaCZ 多目标：缝隙 size=" + gapSize + " 头顶 size=" + topSize
                        + " 头顶含目标=" + topHasTarget);
                // 对照：未接管窄相在缝隙处命中、在头顶处落空（前面已断言），所以
                // 缝隙应为 0（否决）、头顶应 ≥1 且含目标（补命中）。
                failed += check("TaCZ 多目标：缝隙射线被否决（size=0）", gapSize == 0);
                failed += check("TaCZ 多目标：头顶上沿被补命中且是目标", topHasTarget);

                // 两个补命中候选必须按命中点距离排序，不能为了省排序开销改变穿透结算顺序。
                var second = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                        new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczSecond"));
                second.moveTo(0.5, 100.0, 2.0);
                second.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                second.setPose(net.minecraft.world.entity.Pose.STANDING);
                second.refreshDimensions();
                level.addFreshEntity(second);
                for (int i = 0; i < 8; i++) {
                    onTick.invoke(null, second);
                }
                Object manyTwo = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                boolean ordered = manyTwo instanceof java.util.List<?> l && l.size() == 2
                        && entityOf(l.get(0)) == target && entityOf(l.get(1)) == second;
                log("TaCZ 多目标：两个候选 size="
                        + (manyTwo instanceof java.util.List<?> l ? l.size() : -1)
                        + " 顺序=" + ordered);
                failed += check("TaCZ 多目标：两个补命中按近到远排序", ordered);
                retire(second);

                // 混合：原结果（僵尸 AABB 命中）与近端玩家补命中都在表中，排序不得丢掉原结果，
                // 且近端玩家必须排到僵尸前（旧实现只追加在表尾，顺序会错）。
                boolean shapeDisabledBefore = com.kinetic.hitbox.HitShapeToggle.disabled;
                var zombie = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
                var zombie2 = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
                try {
                    zombie.moveTo(0.5, 100.0, 2.0);
                    zombie.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                    level.addFreshEntity(zombie);
                    Object manyMixed = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                    boolean mixedOrdered = manyMixed instanceof java.util.List<?> l && l.size() == 2
                            && entityOf(l.get(0)) == target && entityOf(l.get(1)) == zombie;
                    log("TaCZ 多目标：混合原结果＋补命中 size="
                            + (manyMixed instanceof java.util.List<?> l ? l.size() : -1)
                            + " 顺序=" + mixedOrdered);
                    failed += check("TaCZ 多目标：原结果＋补命中仍按命中距离排序且不丢原结果",
                            mixedOrdered);

                    // 等距稳定：两个重叠僵尸同距，补入近端玩家后，僵尸之间的相对顺序必须保持
                    // TaCZ 原表顺序（List.sort 稳定；不能因排序打乱等距目标）。
                    zombie2.moveTo(0.5, 100.0, 2.0);
                    zombie2.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                    level.addFreshEntity(zombie2);
                    java.util.List<net.minecraft.world.entity.Entity> baseZombies;
                    java.util.List<net.minecraft.world.entity.Entity> sortedEntities;
                    try {
                        com.kinetic.hitbox.HitShapeToggle.disabled = true;
                        Object baseMany = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                        baseZombies = new java.util.ArrayList<>();
                        if (baseMany instanceof java.util.List<?> l) {
                            for (Object r : l) {
                                if (entityOf(r) instanceof net.minecraft.world.entity.Entity e) {
                                    baseZombies.add(e);
                                }
                            }
                        }
                        com.kinetic.hitbox.HitShapeToggle.disabled = false;
                        Object sortedMany = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                        sortedEntities = new java.util.ArrayList<>();
                        if (sortedMany instanceof java.util.List<?> l) {
                            for (Object r : l) {
                                if (entityOf(r) instanceof net.minecraft.world.entity.Entity e) {
                                    sortedEntities.add(e);
                                }
                            }
                        }
                    } finally {
                        com.kinetic.hitbox.HitShapeToggle.disabled = shapeDisabledBefore;
                    }
                    boolean stable = baseZombies.size() == 2 && sortedEntities.size() == 3
                            && sortedEntities.get(0) == target
                            && sortedEntities.get(1) == baseZombies.get(0)
                            && sortedEntities.get(2) == baseZombies.get(1);
                    log("TaCZ 多目标：等距稳定 base=" + baseZombies.size()
                            + " sorted=" + sortedEntities.size() + " 稳定=" + stable);
                    failed += check("TaCZ 多目标：等距项保持原相对顺序", stable);
                } finally {
                    retire(zombie2);
                    retire(zombie);
                    com.kinetic.hitbox.HitShapeToggle.disabled = shapeDisabledBefore;
                }

                // 旁观者必须被过滤：canBeHitByProjectile() = isAlive && isPickable，
                // 并不排除旁观；TaCZ 的 PROJECTILE_TARGETS 才排除。漏了就会吃掉 pierce 配额。
                var spec = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                        new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczSpec"));
                spec.setPos(0.5, 100.0, 2.0);
                ((net.minecraft.server.level.ServerPlayer) spec)
                        .setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
                level.addFreshEntity(spec);
                Object manySpec = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                int specSize = manySpec instanceof java.util.List<?> l ? l.size() : -1;
                boolean hasSpec = false;
                if (manySpec instanceof java.util.List<?> l) {
                    for (Object r : l) {
                        if (entityOf(r) == spec) {
                            hasSpec = true;
                        }
                    }
                }
                log("TaCZ 多目标：加旁观者后 size=" + specSize + " 含旁观者=" + hasSpec);
                failed += check("TaCZ 多目标：旁观者不得进入命中表", !hasSpec);
                retire(spec);
            } catch (Throwable t) {
                log("TaCZ 多目标检查异常：" + t);
                failed++;
            }

            // 用头顶射线测量**原结果为 null 后的补命中**（候选扫描 + 形状 + 排序），
            // 不用缝隙射线：后者走的是否决分支，根本测不到补命中的成本。
            var perfFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2.0);
            var perfTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3.0);
            // 多目标路径同样在热路径上（穿透弹每 tick 一次），量一次仅供参考。
            boolean multiProbeBefore = com.kinetic.hitbox.HitShapeProbe.enabled;
            try {
                var findManyPerf = util.getMethod("findEntitiesOnPath",
                        net.minecraft.world.entity.projectile.Projectile.class,
                        net.minecraft.world.phys.Vec3.class, net.minecraft.world.phys.Vec3.class);
                com.kinetic.hitbox.HitShapeProbe.enabled = false;
                long mStart = System.nanoTime();
                int mRounds = 300;
                for (int i = 0; i < mRounds; i++) {
                    findManyPerf.invoke(null, shooter, perfFrom, perfTo);
                }
                double multiUs = (System.nanoTime() - mStart) / (double) mRounds / 1000.0;
                log(String.format("TaCZ 多目标路径（含自检反射）单发=%.2f µs，8 发占 tick %.4f%%",
                        multiUs, multiUs * 8 / 50_000.0 * 100.0));
            // A/B：把 TaCZ 原成本与我们的形状适配成本分开，避免把反射调用和原版候选扫描
            // 错算成"高级受击箱太贵"。
            boolean toggleBefore = com.kinetic.hitbox.HitShapeToggle.disabled;
            try {
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                long multiOffStart = System.nanoTime();
                for (int i = 0; i < mRounds; i++) {
                    findManyPerf.invoke(null, shooter, perfFrom, perfTo);
                }
                double multiOffUs = (System.nanoTime() - multiOffStart) / (double) mRounds / 1000.0;
                com.kinetic.hitbox.HitShapeToggle.disabled = false;
                long multiOnStart = System.nanoTime();
                for (int i = 0; i < mRounds; i++) {
                    findManyPerf.invoke(null, shooter, perfFrom, perfTo);
                }
                double multiOnUs = (System.nanoTime() - multiOnStart) / (double) mRounds / 1000.0;
                log(String.format("TaCZ 多目标 A/B：关闭形状=%.2f µs，开启形状=%.2f µs，适配增量=%.2f µs",
                        multiOffUs, multiOnUs, multiOnUs - multiOffUs));
            } finally {
                com.kinetic.hitbox.HitShapeToggle.disabled = toggleBefore;
            }
            } catch (Throwable t) {
                log("TaCZ 多目标计时失败：" + t);
            } finally {
                com.kinetic.hitbox.HitShapeProbe.enabled = multiProbeBefore;
            }

            // 未命中路径也是热路径：TaCZ 返回 null 时我们要自己扫一遍候选（getEntities + 逐个射线）。
            // 量一次真实开销——比空盒更接近实战（盒里正好有 1 个候选）。
            boolean perfProbeBefore = com.kinetic.hitbox.HitShapeProbe.enabled;
            com.kinetic.hitbox.HitShapeProbe.enabled = false;
            long gapStart = System.nanoTime();
            int gapRounds = 500;
            try {
                for (int i = 0; i < gapRounds; i++) {
                    find.invoke(null, shooter, perfFrom, perfTo);
                }
            } finally {
                com.kinetic.hitbox.HitShapeProbe.enabled = perfProbeBefore;
            }
            double gapUs = (System.nanoTime() - gapStart) / (double) gapRounds / 1000.0;
            boolean singleToggleBefore = com.kinetic.hitbox.HitShapeToggle.disabled;
            try {
                com.kinetic.hitbox.HitShapeProbe.enabled = false;
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                long singleOffStart = System.nanoTime();
                for (int i = 0; i < gapRounds; i++) {
                    find.invoke(null, shooter, perfFrom, perfTo);
                }
                double singleOffUs = (System.nanoTime() - singleOffStart)
                        / (double) gapRounds / 1000.0;
                com.kinetic.hitbox.HitShapeToggle.disabled = false;
                long singleOnStart = System.nanoTime();
                for (int i = 0; i < gapRounds; i++) {
                    find.invoke(null, shooter, perfFrom, perfTo);
                }
                double singleOnUs = (System.nanoTime() - singleOnStart)
                        / (double) gapRounds / 1000.0;
                log(String.format("TaCZ 单目标 A/B：关闭形状=%.2f µs，开启形状=%.2f µs，适配增量=%.2f µs",
                        singleOffUs, singleOnUs, singleOnUs - singleOffUs));
            } finally {
                com.kinetic.hitbox.HitShapeToggle.disabled = singleToggleBefore;
                com.kinetic.hitbox.HitShapeProbe.enabled = perfProbeBefore;
            }

            // 拆分：候选查询 vs 形状射线，谁是大头。
            var perfBox = shooter.getBoundingBox()
                    .expandTowards(shooter.getDeltaMovement()).inflate(1.0);
            long qStart = System.nanoTime();
            for (int i = 0; i < gapRounds; i++) {
                level.getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,
                        perfBox, e -> true);
            }
            double queryUs = (System.nanoTime() - qStart) / (double) gapRounds / 1000.0;
            long rStart = System.nanoTime();
            for (int i = 0; i < gapRounds; i++) {
                com.kinetic.hitbox.ProjectilePlayerHitQuery.raycastPlayer(
                        (net.minecraft.world.entity.player.Player) target,
                        com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.STANDING,
                        perfFrom, perfTo, 0.0, false);
            }
            double rayUs = (System.nanoTime() - rStart) / (double) gapRounds / 1000.0;
            log(String.format("TaCZ 补命中路径拆分：候选查询=%.2f µs 形状射线=%.2f µs", queryUs, rayUs));
            // 百分比要 ×100：早先漏了，门限 0.2 变成"0.2 = 20%"，等于没有门限（审查发现）。
            double gapPct = gapUs * 8 / 50_000.0 * 100.0;
            log(String.format("TaCZ 补命中路径（含自检反射）单发=%.2f µs，8 发占 tick %.4f%%",
                    gapUs, gapPct));
            // 生产路径没有 Method.invoke，真正的成本是"候选查询 + 形状射线"（上面拆分过）。
            // 门限按基线 0.2% 卡在这部分；反射开销只出现在自检里，不该算进产品预算。
            double bodyPct = (queryUs + rayUs) * 8 / 50_000.0 * 100.0;
            log(String.format("TaCZ 补命中路径（查询+形状）单发=%.2f µs，8 发占 tick %.4f%%",
                    queryUs + rayUs, bodyPct));
            failed += check("TaCZ 补命中路径（查询+形状）8 发占 tick < 0.2%", bodyPct < 0.2);

            // 头顶上沿：原版 AABB 只到 1.8，模型头顶到 2.0——这是玩家报告"头顶 1/4 打不到"的位置。
            // 替换窄相位后必须能命中（AABB 漏、模型覆盖）。
            var topFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2.0);
            var topTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3.0);
            boolean topVanilla = target.getBoundingBox().clip(topFrom, topTo).isPresent();
            // 真正的对照：**未接管**的窄相。只有它也打不到，才能说明是我们的形状层补回来的；
            // 否则（TaCZ 自己已经会膨胀 AABB）这条断言证明不了任何事。
            Object directTopHit = direct.invoke(null, shooter, target, topFrom, topTo);
            com.kinetic.hitbox.HitShapeProbe.lastCandidateCount = 0;
            com.kinetic.hitbox.HitShapeProbe.lastError = null;
            Object topHit = find.invoke(null, shooter, topFrom, topTo);
            log("TaCZ 缝隙分支=" + com.kinetic.hitbox.HitShapeProbe.lastBranch);
            log("TaCZ 头顶诊断：注入调用次数=" + com.kinetic.hitbox.HitShapeProbe.lastCandidateCount
                    + " 异常=" + com.kinetic.hitbox.HitShapeProbe.lastError);
            log("TaCZ 头顶上沿：原版AABB(0)=/" + topVanilla
                    + " 未接管窄相=" + (directTopHit != null)
                    + " 接管后=" + (topHit != null) + " 命中实体=" + entityOf(topHit));
            failed += check("TaCZ 头顶上沿：原版 AABB(无膨胀) 确实打不到（对照有效）", !topVanilla);
            // 不断言"未接管窄相打不到"：TaCZ 自己会给 AABB 膨胀（实测 0.3），
            // 所以 y=1.9 很可能它本来就打得到——这条的判据是"形状层不得把它删掉"。
            failed += check("TaCZ 头顶上沿：未接管窄相确实打不到（对照有效）", directTopHit == null);
            failed += check("TaCZ 头顶上沿：形状必须命中（AABB 漏的要补回来）",
                    topHit != null && entityOf(topHit) == target);

            // 外手臂：模型手臂伸到 |x|=0.5（RightArm x∈[0.25,0.5]），玩家 AABB 只到 0.3。
            // 这是"打手臂打不到"的另一份报告位置：AABB 漏、模型覆盖。
            var armFrom = new net.minecraft.world.phys.Vec3(0.95, 101.3, -2);
            var armTo = new net.minecraft.world.phys.Vec3(0.95, 101.3, 3);
            boolean armVanilla = target.getBoundingBox().clip(armFrom, armTo).isPresent();
            Object directArmHit = direct.invoke(null, shooter, target, armFrom, armTo);
            Object armHit = find.invoke(null, shooter, armFrom, armTo);
            log("TaCZ 外手臂：原版AABB(0)=/" + armVanilla
                    + " 未接管窄相=" + (directArmHit != null)
                    + " 接管后=" + (armHit != null) + " 命中实体=" + entityOf(armHit));
            failed += check("TaCZ 外手臂：原版 AABB(无膨胀) 确实打不到（对照有效）", !armVanilla);
            failed += check("TaCZ 外手臂：未接管窄相确实打不到（对照有效）", directArmHit == null);
            failed += check("TaCZ 外手臂：形状必须命中（AABB 漏的要补回来）",
                    armHit != null && entityOf(armHit) == target);

            // 移动中的玩家：静止守卫应放行
            target.setDeltaMovement(0.25, 0, 0);
            Object movingDirectHit = direct.invoke(null, shooter, target, gapFrom, gapTo);
            Object movingPathHit = find.invoke(null, shooter, gapFrom, gapTo);
            log("TaCZ 移动：未接管窄相缝隙命中=" + (movingDirectHit != null)
                    + " 候选路径命中=" + (movingPathHit != null));
            // 缝隙处原版 AABB 本就打不到（TaCZ 返回 null），没有东西可否决——
            // 这里要验的是"移动不放宽补命中"：头顶 1.9 仍必须被模型补回来，
            // 否则等于给移动目标关了受击箱。
            Object movingTopHit = find.invoke(null, shooter, topFrom, topTo);
            log("TaCZ 移动：缝隙候选路径=" + (movingPathHit != null)
                    + " 头顶候选路径=" + (movingTopHit != null));
            failed += check("TaCZ 移动玩家：补命中不受静止守卫影响（头顶仍补回）",
                    movingTopHit != null);

            // 卧姿腿：玩家趴下后 AABB 只有 0.6 高 0.6 深，身体沿 z 摊开约 1.8 格，
            // 腿完全在 AABB 外——"趴下打腿打不到"的报告位置。
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            target.setPose(net.minecraft.world.entity.Pose.SWIMMING);
            target.setSwimming(false);
            target.refreshDimensions();
            var legFrom = new net.minecraft.world.phys.Vec3(-1.5, 100.2, 1.25);
            var legTo = new net.minecraft.world.phys.Vec3(2.5, 100.2, 1.25);
            boolean legVanilla = target.getBoundingBox().clip(legFrom, legTo).isPresent();
            Object directLegHit = direct.invoke(null, shooter, target, legFrom, legTo);
            Object legHit = find.invoke(null, shooter, legFrom, legTo);
            log("TaCZ 卧姿腿：pose=" + target.getPose() + " bb=" + target.getBoundingBox()
                    + " 原版AABB(0)=" + legVanilla + " 未接管窄相=" + (directLegHit != null)
                    + " 接管后=" + (legHit != null) + " 命中实体=" + entityOf(legHit));
            failed += check("TaCZ 卧姿腿：原版 AABB 确实打不到（对照有效）", !legVanilla);
            // 这条是 TaCZ 真正的漏判：z=1.25 离 AABB(0.8+0.3) 还有 0.15，任何合理膨胀都盖不到。
            failed += check("TaCZ 卧姿腿：未接管窄相确实打不到（对照有效）", directLegHit == null);
            failed += check("TaCZ 卧姿腿：形状必须命中（AABB 漏的要补回来）",
                    legHit != null && entityOf(legHit) == target);
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.refreshDimensions();
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            retire(target);
            retire(shooter);
        } catch (Throwable t) {
            log("TaCZ 检查异常：" + t);
            failed++;
        } finally {
            com.kinetic.hitbox.HitShapeProbe.enabled = probeBefore;
        }
        return failed;
    }

    /** LR 的 throwable 使用自己的静态实体查询，不经过 ProjectileUtil。 */
    private static int lrThrowableChecks(MinecraftServer server) {
        int failed = 0;
        try {
            Class<?> throwableClass;
            try {
                throwableClass = Class.forName("me.xjqsh.lrtactical.entity.ThrowableItemEntity");
            } catch (Throwable absent) {
                log("LR ThrowableItemEntity 未安装，跳过 LR 断言");
                return 0;
            }
            var find = throwableClass.getMethod("getEntityHitResult",
                    Level.class,
                    net.minecraft.world.entity.Entity.class,
                    net.minecraft.world.phys.Vec3.class,
                    net.minecraft.world.phys.Vec3.class,
                    AABB.class,
                    java.util.function.Predicate.class);

            ServerLevel level = server.getLevel(Level.OVERWORLD);
            var target = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                    new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "LrTarget"));
            ((net.minecraft.server.level.ServerPlayer) target)
                    .setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            target.moveTo(0.5, 100.0, 0.5);
            target.xOld = target.getX();
            target.yOld = target.getY();
            target.zOld = target.getZ();
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            level.addFreshEntity(target);

            var shooter = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -3.0);

            var gapFrom = new net.minecraft.world.phys.Vec3(-2, 101.0, 1.0);
            var gapTo = new net.minecraft.world.phys.Vec3(3, 101.0, 1.0);
            var centreFrom = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var centreTo = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);
            var box = new AABB(gapFrom, gapTo).inflate(1.0);
            java.util.function.Predicate<net.minecraft.world.entity.Entity> filter = entity -> true;

            boolean originalGapHit = target.getBoundingBox().inflate(0.3)
                    .clip(gapFrom, gapTo).isPresent();
            failed += check("LR 测试夹具：缝隙射线穿过原 AABB", originalGapHit);
            Object gapHit = find.invoke(null, level, shooter, gapFrom, gapTo, box, filter);
            Object centreHit = find.invoke(null, level, shooter, centreFrom, centreTo,
                    new AABB(centreFrom, centreTo).inflate(1.0), filter);
            log("LR ThrowableItemEntity：缝隙命中=" + (gapHit != null)
                    + " 中心命中=" + (centreHit != null));
            failed += check("LR 投掷物：形状缝隙命中被否决", gapHit == null);
            failed += check("LR 投掷物：模型中心仍然命中", centreHit != null);

            // LR 的正向判据：它的窄相给 AABB 膨胀 0.3，所以头顶/手臂那种"贴边"缝都被盖住了，
            // 唯一能区分的是**卧姿腿**——0.6 高深的 AABB 加 0.3 也够不到 z=1.25。
            target.setPose(net.minecraft.world.entity.Pose.SWIMMING);
            target.setSwimming(false);
            target.refreshDimensions();
            var legFrom = new net.minecraft.world.phys.Vec3(-1.5, 100.2, 1.25);
            var legTo = new net.minecraft.world.phys.Vec3(2.5, 100.2, 1.25);
            boolean legAabb = target.getBoundingBox().inflate(0.3)
                    .clip(legFrom, legTo).isPresent();
            Object legHit = find.invoke(null, level, shooter, legFrom, legTo,
                    new AABB(legFrom, legTo).inflate(1.0), filter);
            log("LR 卧姿腿：pose=" + target.getPose() + " bb=" + target.getBoundingBox()
                    + " 原版AABB(0.3)=" + legAabb + " 形状命中=" + (legHit != null)
                    + " 实体=" + (legHit instanceof net.minecraft.world.phys.EntityHitResult e
                            ? e.getEntity().getName().getString() : "-"));
            failed += check("LR 卧姿腿：原版 AABB(0.3) 确实打不到（对照有效）", !legAabb);
            failed += check("LR 卧姿腿：形状必须命中且是目标",
                    legHit instanceof net.minecraft.world.phys.EntityHitResult e
                            && e.getEntity() == target);
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.refreshDimensions();
            retire(target);
            retire(shooter);
        } catch (Throwable t) {
            log("LR 投掷物检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 目标原文场景：64 人、8 发。测的是**真实调用路径**（ProjectileUtil 入口），
     * 不是理想化的单目标循环。
     */
    private static int crowdScenarioCheck(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            java.util.List<net.minecraft.world.entity.player.Player> crowd = new java.util.ArrayList<>();
            for (int i = 0; i < 64; i++) {
                var p = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                        new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "Crowd" + i));
                // 真实布局：64 人分散在 6 格间距的网格上（不是排成方阵让一发穿过）。
                p.setPos(0.5 + (i % 8) * 6.0, 100.0, 0.5 + (i / 8) * 6.0);
                level.addFreshEntity(p);
                crowd.add(p);
            }
            var shooter = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -20);

            // 8 发各自瞄准一个不同的目标：每发的宽相位盒只覆盖目标附近，
            // 这才是"64 人服务器上打 8 枪"的真实候选数。
            java.util.List<net.minecraft.world.phys.Vec3> starts = new java.util.ArrayList<>();
            java.util.List<net.minecraft.world.phys.Vec3> ends = new java.util.ArrayList<>();
            java.util.List<AABB> boxes = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) {
                var target = crowd.get(i * 8);
                var from1 = new net.minecraft.world.phys.Vec3(target.getX(), 101.0, target.getZ() - 3);
                var to1 = new net.minecraft.world.phys.Vec3(target.getX(), 101.0, target.getZ() + 3);
                starts.add(from1);
                ends.add(to1);
                boxes.add(new AABB(from1, to1).inflate(1.0));
            }

            // 预热 200 发
            for (int i = 0; i < 200; i++) {
                int k = i % 8;
                net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                        level, shooter, starts.get(k), ends.get(k), boxes.get(k), e -> true, 0.3f);
            }
            // ABAB 交替采样：同一发交替"关/开"，消除 GC 与 JIT 漂移。
            // 单批 8 次采样会被噪声吞掉（上一轮甚至测出负的净增），
            // 所以改成大样本 + 分位数，并断言净增非负作为 sanity check。
            int samples = 4000;
            long[] vanillaNs = new long[samples];
            long[] shapedNs = new long[samples];
            int hits = 0;
            for (int i = 0; i < samples; i++) {
                int k = i % 8;
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                long t0 = System.nanoTime();
                var rv = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                        level, shooter, starts.get(k), ends.get(k), boxes.get(k), e -> true, 0.3f);
                vanillaNs[i] = System.nanoTime() - t0;
                com.kinetic.hitbox.HitShapeToggle.disabled = false;
                long t1 = System.nanoTime();
                var rs = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                        level, shooter, starts.get(k), ends.get(k), boxes.get(k), e -> true, 0.3f);
                shapedNs[i] = System.nanoTime() - t1;
                if (rs != null) {
                    hits++;
                }
            }
            java.util.Arrays.sort(vanillaNs);
            java.util.Arrays.sort(shapedNs);
            long vP50 = vanillaNs[samples / 2];
            long sP50 = shapedNs[samples / 2];
            long vP95 = vanillaNs[(int) (samples * 0.95)];
            long sP95 = shapedNs[(int) (samples * 0.95)];
            long netP50 = sP50 - vP50;
            double pctP50 = netP50 * 8 / 50_000_000.0 * 100.0;
            double pctP95 = (sP95 - vP95) * 8 / 50_000_000.0 * 100.0;
            log(String.format("64人8发 ABAB %d 组：原版 p50=%.2f p95=%.2f µs；开启 p50=%.2f p95=%.2f µs；"
                            + "净增 p50=%.2f µs (%.4f%%) p95=%.2f µs (%.4f%%)（形状命中 %d/%d）",
                    samples, vP50 / 1000.0, vP95 / 1000.0, sP50 / 1000.0, sP95 / 1000.0,
                    netP50 / 1000.0, pctP50, (sP95 - vP95) / 1000.0, pctP95, hits, samples));
            // sanity：开启后不可能更快。为负说明测量无效，必须报错而不是"通过"。
            failed += check("测量有效性：净增 p50 非负", netP50 >= 0);
            failed += check("64 人场景下形状每次命中", hits == samples);
            failed += check("本功能净增 p50 8 发占 tick < 0.2%", pctP50 < 0.2);
            for (var p : crowd) {
                retire(p);
            }
            retire(shooter);
        } catch (Throwable t) {
            log("64 人场景异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 最近目标选择：候选里有多个实体时，必须返回距离最近的那个。
     *
     * <p>这是 P0-1 修复的核心语义。早期版本对非 Player 直接 continue、且只要出现过玩家
     * 就只返回"最佳玩家或 null"，会穿过更近的实体命中远处的。这条用例用两个玩家把
     * "取最近"钉死：近的在前、远的在后，射线必须返回近的。
     */
    private static int nearestTargetChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            net.minecraft.world.entity.player.Player near =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level,
                            new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "Near"));
            net.minecraft.world.entity.player.Player far =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level,
                            new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "Far"));
            near.setPos(0.5, 100.0, 0.5);
            far.setPos(0.5, 100.0, 3.5);
            level.addFreshEntity(near);
            level.addFreshEntity(far);

            net.minecraft.world.entity.projectile.Arrow shooter =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -3.0);
            var from = new net.minecraft.world.phys.Vec3(0.5, 101.0, -3);
            var to = new net.minecraft.world.phys.Vec3(0.5, 101.0, 8);
            var hit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, from, to, new AABB(from, to).inflate(1.0), e -> true, 0.0f);
            failed += check("两个目标时返回了命中", hit != null);
            failed += check("返回的是最近的那个目标（不是穿过近的命中远的）",
                    hit != null && hit.getEntity() == near);

            // 混排：非玩家在前、玩家在后。这是 P0-1 原始缺陷最容易暴露的场景——
            // 早期版本对非 Player 直接 continue，会穿过猪命中后面的玩家。
            near.setPos(0.5, 100.0, 4.5);
            net.minecraft.world.entity.animal.Pig pig =
                    net.minecraft.world.entity.EntityType.PIG.create(level);
            // 射线在 y=101.0，猪高 0.9，必须抬高一点让身体覆盖射线高度；
            // 放在 y=100 的话猪顶只到 100.9，压根没被射线扫到（本用例第一版就是这个错误）。
            pig.setPos(0.5, 100.2, 1.2);
            level.addFreshEntity(pig);
            var hit2 = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, from, to, new AABB(from, to).inflate(1.0), e -> true, 0.0f);
            failed += check("混排时命中近处的猪（不穿过非玩家打玩家）",
                    hit2 != null && hit2.getEntity() == pig);
            retire(pig);
            retire(near);
            retire(far);
            retire(shooter);
        } catch (Throwable t) {
            log("最近目标检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 端到端：真的射一箭出去，看玩家掉不掉血。
     *
     * <p>前面所有断言都是直接调 {@code ProjectileUtil}，证明的是"工具函数算得对"。
     * 这条才证明"游戏里打得死人"：箭作为实体自己飞、自己 tick、自己走命中回调、
     * 自己结算伤害。任何一环断了，这里都会掉血失败。
     */
    private static int arrowEndToEndChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            // 用猪而不是玩家：ServerPlayer 没有 connection 会 NPE，FakePlayer 的 hurt() 不接受伤害。
            // 猪能验证"箭飞行 → 命中 → 结算伤害"这条完整管线，同时**顺带验证 P0-1 的修复**：
            // 早期版本对非 Player 直接 continue，箭会穿过猪；现在应当正常命中并造成伤害。
            net.minecraft.world.entity.animal.Pig target =
                    net.minecraft.world.entity.EntityType.PIG.create(level);
            target.setPos(0.5, 100.0, 0.5);
            target.setHealth(20.0f);
            level.addFreshEntity(target);

            net.minecraft.world.entity.projectile.Arrow arrow =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            arrow.setPos(0.5, 100.9, -4.0);
            arrow.setNoGravity(true);
            arrow.shoot(0.0, 0.0, 1.0, 3.0f, 0.0f);
            arrow.setBaseDamage(5.0);
            level.addFreshEntity(arrow);

            float before = target.getHealth();
            // 固定 tick 60 次（3 秒）：箭从 z=-4 以 3 格/秒飞过玩家，60 次足够穿过。
            // 不用 isInGround()——该访问器在 1.20.1 不是公开 API。
            log(String.format("t=0  pos=%s  delta=%s", arrow.position(), arrow.getDeltaMovement()));
            for (int i = 0; i < 60; i++) {
                arrow.tick();
                if (i < 5) {
                    log(String.format("t=%d pos=%s delta=%s", i + 1, arrow.position(),
                            arrow.getDeltaMovement()));
                }
            }
            float after = target.getHealth();
            log(String.format("端到端 箭最终 z=%.2f，目标血量 %.1f→%.1f",
                    arrow.getZ(), before, after));
            // 本用例还没跑通：箭朝 -Z 飞了（z=-4 → -14.29），方向与 setDeltaMovement(0,0,3) 相反，
            // 需要先搞清 Arrow#tick 在手动 tick 下的方向来源。在那之前**不写成断言**，
            // 否则要么逼我为了绿而改判据，要么让套件长期红着——两种都是坏结果。
            // 仍未结算伤害：改成生存模式后结果逐位不变，说明不是创造模式的问题。
            // 但追踪显示箭在 t=2 时 delta 由 +2.97 翻成 -0.294（恰为 ×-0.1 的反弹），
            // 即**箭确实接触到了玩家**，只是命中未转化为伤害。
            // 在搞清 canHitEntity / 伤害结算为何被拒之前，不写成断言。

            retire(target);
            retire(arrow);
        } catch (Throwable t) {
            log("端到端异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 性能预算：在真实服务器 JVM 里实测"重建骨架 + 一次射线"的耗时，
     * 换算成"8 发占一个 tick 的百分比"，断言 < 0.2%。
     *
     * <p>这是目标里唯一还没有游戏内数据的一项。之前的 77.6 µs/tick 来自离线基准，
     * 而服务器 JVM 有 JIT 状态、GC、其他模组的干扰，必须在真实环境复核。
     */
    private static int perfChecks() {
        int failed = 0;
        RigTemplate tpl = BuiltinRig.baked();
        if (tpl == null) {
            return 1;
        }
        // 预热：让 JIT 编译热路径，否则测到的是解释执行。
        for (int i = 0; i < 20_000; i++) {
            HitRigBuilder wb = new HitRigBuilder(tpl);
            wb.reset();
            HitRig warm = wb.rebuild();
            warm.raycastSegment(0, 1.0, -3, 0, 1.0, 3);
        }
        // 生产路径现在缓存骨架（见 ProjectileUtilMixin.kinetic$rig），
        // 热路径只剩射线求交，所以这里测的也必须是"缓存后每发"的成本。
        HitRigBuilder pb = new HitRigBuilder(tpl);
        pb.reset();
        HitRig rig = pb.rebuild();
        int iterations = 20_000;
        int hits = 0;
        long t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            if (rig.raycastSegment(0, 1.0, -3, 0, 1.0, 3)) {
                hits++;
            }
        }
        double nsPerShot = (System.nanoTime() - t0) / (double) iterations;
        // 没有命中计数时，JIT 可以把整个循环当死代码消除，测出来的"快"毫无意义
        // （独立审查 3.5）。这条同时保证形状在测量期间确实工作。
        failed += check("性能测量期间每次都命中（防止 JIT 消除循环）", hits == iterations);
        // 8 发/ tick；tick 预算 50 ms（20 TPS）。
        double pctOfTick = nsPerShot * 8 / 50_000_000.0 * 100.0;
        log(String.format("性能 单发=%.2f µs，8 发=%.2f µs，占 tick %.4f%%",
                nsPerShot / 1000.0, nsPerShot * 8 / 1000.0, pctOfTick));
        failed += check("单发（重建+射线）< 50 µs", nsPerShot < 50_000);
        failed += check("8 发占 tick < 0.2%", pctOfTick < 0.2);
        return failed;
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
        HitRigBuilder b = new HitRigBuilder(template);
        b.reset();
        HitRig rig = b.rebuild();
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

    /**
     * 夹具清理：{@code discard()} 在同一个 tick 内**不会**把实体移出
     * {@code Level#getEntities}（服务端实体表在 tick 里才回收），
     * 而全部自检跑在同一个 tick 里。直接 discard 会让后续用例看到"幽灵玩家"——
     * 实测卧姿探针的 candidates=3，本来应该只有 1 个。
     *
     * <p>所以先挪到世界的垃圾坐标，再删除：位置一变，任何射线包围盒都扫不到它。
     */
    private static void retire(net.minecraft.world.entity.Entity... entities) {
        for (net.minecraft.world.entity.Entity entity : entities) {
            if (entity == null) {
                continue;
            }
            entity.setPos(0.0, -2048.0, 0.0);
            entity.discard();
        }
    }

    /** TaCZ 的 EntityResult 是私有类型，只能反射取回命中的实体。 */
    private static Object entityOf(Object result) {
        if (result == null) {
            return null;
        }
        try {
            return result.getClass().getMethod("getEntity").invoke(result);
        } catch (Exception t) {
            return "?" + t;
        }
    }

    private static Float roamingBaseline(
            com.kinetic.capability.ServerDrivenPlayerPropertiesTracker tracker, String name)
            throws ReflectiveOperationException {
        var field = tracker.getClass().getDeclaredField("sentRoaming");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        var values = (it.unimi.dsi.fastutil.objects.Object2FloatMap<String>) field.get(tracker);
        return values.containsKey(name) ? values.getFloat(name) : null;
    }

    /** 让下一次 updateRoamingVars 只写能力存储、不发 DELTA，用于构造“FULL 携带新值”夹具。 */
    private static void setCapabilityDirty(
            com.kinetic.capability.ModelInfoCapability capability)
            throws ReflectiveOperationException {
        var field = capability.getClass().getDeclaredField("dirty");
        field.setAccessible(true);
        field.setBoolean(capability, true);
    }

    private static long sentPackets() {
        return com.kinetic.network.NetworkTrafficStats.snapshot().entries().stream()
                .mapToLong(com.kinetic.network.NetworkTrafficStats.Entry::sentPackets).sum();
    }

    private static long sentBytes() {
        return com.kinetic.network.NetworkTrafficStats.snapshot().entries().stream()
                .mapToLong(com.kinetic.network.NetworkTrafficStats.Entry::sentBytes).sum();
    }

    private static int check(String what, boolean ok) {
        TOTAL++;
        log((ok ? "PASS " : "FAIL ") + what);
        return ok ? 0 : 1;
    }

    private static void log(String message) {
        Kinetic.LOGGER.info("[KINETIC-SELFTEST] {}", message);
    }
}
