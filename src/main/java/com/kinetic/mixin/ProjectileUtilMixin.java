package com.kinetic.mixin;

import com.kinetic.hitbox.BuiltinRig;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.RigTemplate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * 把原版投射物的窄相位从"AABB 求交"换成"逐骨骼形状求交"。
 *
 * <p>只对**站立且 inflate 为 0** 的玩家生效，其余一律走原版逻辑。这个范围是刻意的，
 * 由独立审查（2026-12）逼出来的：
 *
 * <ul>
 *   <li><b>非玩家必须继续走原版</b>：早先版本对非 Player 直接 {@code continue}，
 *       只要候选里出现玩家就只返回玩家——箭会穿过更近的僵尸、或隔着怪命中后面的玩家。</li>
 *   <li><b>inflate 必须生效</b>：原版对每个候选做 {@code getBoundingBox().inflate(inflate)}，
 *       箭走 6 参重载时 inflate=0.3。{@code HitRig} 现在把 inflate 加到每个盒的半尺寸上，
 *       与原版等价；忽略它会平白少 0.3 格判定，制造"打到模型却没伤害"。</li>
 *   <li><b>姿态必须匹配</b>：骨架只有站立一副，蹲下/游泳/骑乘高度不同时必须退回。</li>
 * </ul>
 *
 * <p>结论：本 mixin 是**保守收窄**，不追求覆盖率。任何拿不准的情况都交还原版。
 */
@Mixin(net.minecraft.world.entity.projectile.ProjectileUtil.class)
public class ProjectileUtilMixin {


    @Unique
    private static RigTemplate kinetic$template;
    @Unique
    private static boolean kinetic$templateFailed;
    @Unique
    private static HitRig kinetic$rig;

    @Inject(method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("HEAD"), cancellable = true)
    private static void kinetic$shapeAwareHitResult(Level level, Entity shooter, Vec3 start, Vec3 end,
                                                    AABB box, Predicate<Entity> filter, float inflate,
                                                    CallbackInfoReturnable<EntityHitResult> cir) {
        if (com.kinetic.hitbox.HitShapeToggle.disabled) {
            return;
        }
        com.kinetic.hitbox.HitShapeProbe.lastCandidateCount = 0;
        // inflate 现在由 HitRig 支持（半尺寸 + inflate），语义与原版 AABB.inflate 一致。
        try {
            Entity bestEntity = null;
            Vec3 bestHit = null;
            double bestDist = Double.MAX_VALUE;
            int candidateCount = 0;

            // 完整复刻原版循环：非玩家走原版 clip，玩家走形状，最后统一比距离。
            for (Entity candidate : level.getEntities(shooter, box, filter)) {
                com.kinetic.hitbox.HitShapeProbe.lastCandidateCount = ++candidateCount;
                AABB candidateBox = candidate.getBoundingBox().inflate(inflate);
                if (!(candidate instanceof Player player)) {
                    Optional<Vec3> vanilla = candidateBox.clip(start, end);
                    if (vanilla.isPresent()) {
                        double d = start.distanceToSqr(vanilla.get());
                        if (d < bestDist) {
                            bestDist = d;
                            bestEntity = candidate;
                            bestHit = vanilla.get();
                        }
                    }
                    continue;
                }
                boolean prone = kinetic$isProne(player);
                com.kinetic.hitbox.HitShapeProbe.lastProne = prone;
                if (!prone && !kinetic$matchesStanding(player)) {
                    Optional<Vec3> vanilla = candidateBox.clip(start, end);
                    if (vanilla.isPresent()) {
                        double d = start.distanceToSqr(vanilla.get());
                        if (d < bestDist) {
                            bestDist = d;
                            bestEntity = player;
                            bestHit = vanilla.get();
                        }
                    }
                    continue;
                }
                // 粗筛：形状恒在（膨胀后的）AABB 内，所以 AABB 不中必然形状不中。
                // 64 候选/发的场景里，绝大多数候选在这一步就被剔掉，
                // 不必付坐标变换 + 逐盒求交的代价。
                Optional<Vec3> coarse = candidateBox.clip(start, end);
                if (coarse.isEmpty()) {
                    continue;
                }
                HitRig rig = kinetic$rig();
                if (rig == null || !rig.isBuilt()) {
                    return; // 形状不可用：整体交还原版
                }
                double[] ls = kinetic$scratch();
                double[] le = kinetic$scratch2();
                kinetic$toLocal(player, start, prone, ls);
                kinetic$toLocal(player, end, prone, le);
                Vec3 worldHit = null;
                boolean kinetic$hit = rig.raycastSegment(ls[0], ls[1], ls[2], le[0], le[1], le[2], inflate);
                com.kinetic.hitbox.HitShapeProbe.lastLocal =
                        new double[]{ls[0], ls[1], ls[2], le[0], le[1], le[2]};
                com.kinetic.hitbox.HitShapeProbe.lastHit = kinetic$hit;
                if (kinetic$hit) {
                    com.kinetic.hitbox.HitShapeProbe.lastPart = rig.hitPart();
                    // hitT 是**世界距离**（raycast 内部用归一化方向 + maxT=长度），
                    // 不是 0..1 的比例。拿它乘整条 delta 会把命中点甩到射线外
                    // （实测 yaw45 时 z=9.5，远超射线终点 3）。
                    double dx = le[0] - ls[0];
                    double dy = le[1] - ls[1];
                    double dz = le[2] - ls[2];
                    double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    double t = rig.hitT();
                    double hx = ls[0];
                    double hy = ls[1];
                    double hz = ls[2];
                    if (len > 1e-9) {
                        hx += dx / len * t;
                        hy += dy / len * t;
                        hz += dz / len * t;
                    }
                    double[] wh = kinetic$scratch3();
                    kinetic$toWorld(player, hx, hy, hz, prone, wh);
                    worldHit = new Vec3(wh[0], wh[1], wh[2]);
                }
                // 不再用 contains 回退：原版 AABB.clip 在起点位于盒内时返回 empty，
                // 这里凭空造一个 d=0 的贴脸命中，会让穿透中的箭每 tick 命中一次（重复伤害）。
                // （独立审查 1.3）
                if (worldHit == null) {
                    com.kinetic.hitbox.HitShapeProbe.lastPart = null;
                    continue;
                }
                double d = start.distanceToSqr(worldHit);
                if (d < bestDist) {
                    bestDist = d;
                    bestEntity = player;
                    bestHit = worldHit;
                }
            }
            cir.setReturnValue(bestEntity == null ? null : new EntityHitResult(bestEntity, bestHit));
        } catch (Throwable t) {
            // 任何异常都不干预，保持原版行为
        }
    }

    /**
     * 是否处于"趴/爬"姿态。
     *
     * <p>只认 {@code Pose.SWIMMING} 且**不在真正游泳**、不在鞘翅飞行：
     * 真游泳与鞘翅是另外的姿态，套用趴姿变换会与渲染不符。
     * （客户端 ProneAction 的判据是 swimmingPose && !swimming && onGround，这里取服务端可得的部分。）
     */
    @Unique
    private static boolean kinetic$isProne(Player player) {
        return player.getPose() == net.minecraft.world.entity.Pose.SWIMMING
                && !player.isSwimming()
                && !player.isFallFlying();
    }

    /** 姿态是否与"站立"骨架相符：高度 1.8，且没有骑乘/爬梯/游泳/趴下。 */
    @Unique
    private static boolean kinetic$matchesStanding(Player player) {
        return Math.abs(player.getBbHeight() - 1.8D) < 0.01D
                && !player.isPassenger()
                && !player.isSwimming()
                && !player.isFallFlying()
                && player.getPose() == net.minecraft.world.entity.Pose.STANDING;
    }

    /**
     * 世界坐标 → 模型局部坐标。
     *
     * <p>yaw 用 {@code 180 - yBodyRot}：渲染侧就是这个约定
     * （{@code GeoEntityRenderer.setupRotations} / {@code RenderUtil} 都是 180-yaw）。
     * 早先写成 {@code -yBodyRot} 是镜像错误，只在 0/90/180/270 上碰巧重合。
     */
    /** 复用的输出数组：避免每候选分配 Vec3（64 人场景里分配开销压过计算）。 */
    @Unique
    private static double[] s0;
    @Unique
    private static double[] s1;
    @Unique
    private static double[] s2;

    @Unique
    private static double[] kinetic$scratch() {
        if (s0 == null) {
            s0 = new double[3];
            s1 = new double[3];
            s2 = new double[3];
        }
        return s0;
    }

    @Unique
    private static double[] kinetic$scratch2() {
        kinetic$scratch();
        return s1;
    }

    @Unique
    private static double[] kinetic$scratch3() {
        kinetic$scratch();
        return s2;
    }

    @Unique
    private static void kinetic$toWorld(Player player, double x, double y, double z,
                                        boolean prone, double[] out) {
        double ly = y;
        double lz = z;
        if (prone) {
            double[] tmp = kinetic$scratch3();
            com.kinetic.hitbox.ProneTransform.standingToProne(x, y, z, tmp);
            ly = tmp[1];
            lz = tmp[2];
        }
        double yaw = -Math.toRadians(180.0 - player.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        out[0] = player.getX() + x * cos - lz * sin;
        out[1] = player.getY() + ly;
        out[2] = player.getZ() + x * sin + lz * cos;
    }

    @Unique
    private static void kinetic$toLocal(Player player, Vec3 world, boolean prone, double[] out) {
        Vec3 relative = world.subtract(player.position());
        double yaw = Math.toRadians(180.0 - player.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        double yx = relative.x * cos - relative.z * sin;
        double yy = relative.y;
        double yz = relative.x * sin + relative.z * cos;
        if (!prone) {
            out[0] = yx;
            out[1] = yy;
            out[2] = yz;
            return;
        }
        // 复用 ProneTransform（有往返一致性单测），避免 mixin 里再维护一份相同公式。
        com.kinetic.hitbox.ProneTransform.proneToStanding(yx, yy, yz, out);
    }

    @Unique
    private static Vec3 kinetic$toWorld(Player player, double x, double y, double z, boolean prone) {
        double ly = y;
        double lz = z;
        if (prone) {
            double a = Math.toRadians(90.0);
            double ca = Math.cos(a);
            double sa = Math.sin(a);
            // 正向 Rx(+90)
            ly = y * ca - z * sa;
            lz = y * sa + z * ca;
        }
        // 必须是 toLocal 的严格逆：toLocal = Rx(-90) · R(θ)，
        // 所以 toWorld 必须 = R(-θ) · Rx(+90)——先 Rx，再用**负**角度反 yaw。
        // 早先两处都用 +θ，复合出 R(2θ)，命中点会随 yaw 偏到身体外（0/90° 恰好看不出）。
        double yaw = -Math.toRadians(180.0 - player.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        return new Vec3(player.getX() + x * cos - lz * sin, player.getY() + ly,
                player.getZ() + x * sin + lz * cos);
    }

    /**
     * 缓存的骨架。姿态固定（站立、无动画），所以只需要构建一次。
     *
     * <p>此前每次查询都 {@code new HitRigBuilder + rebuild}（约 15 KB/次），
     * 8 发 × 多候选把它推到 tick 的 0.2% 以上。缓存后热路径只剩射线求交。
     *
     * <p><b>线程约束</b>：{@code HitRig} 内部用可变字段保存命中结果，只能顺序复用。
     * 服务端的投射物命中检测跑在主线程，满足这个前提；若将来要在并行线程查询，
     * 必须改回每次新建或改为无状态 API。
     */
    @Unique
    private static HitRig kinetic$rig() {
        if (kinetic$templateFailed) {
            return null;
        }
        if (kinetic$rig == null) {
            if (kinetic$template == null) {
                kinetic$template = BuiltinRig.baked();
                if (kinetic$template == null) {
                    kinetic$templateFailed = true;
                    return null;
                }
            }
            // 必须 reset()：builder 的 euler 初值全 0，不 reset 会丢掉骨骼的静止旋转
            // （内置模型 DownBody -1.9°、双腿 ±1.9°），得到的不是生产形状。（独立审查 1.5）
            HitRigBuilder builder = new HitRigBuilder(kinetic$template);
            builder.reset();
            kinetic$rig = builder.rebuild();
        }
        return kinetic$rig;
    }
}
