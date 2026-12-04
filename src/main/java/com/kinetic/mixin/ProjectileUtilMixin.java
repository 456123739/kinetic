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
 * <p>这是普适命中层的核心：原版所有投射物（箭、三叉戟、雪球、鸡蛋、药水、火球）都走
 * {@code ProjectileUtil.getEntityHitResult}，因此一处替换即可覆盖它们，不需要逐个模组接入。
 *
 * <p>只对**玩家**替换；其他实体继续走原版路径——生物、船、盔甲架没有骨骼形状，
 * 强行替换会让它们变得打不中。
 *
 * <p>任何一步失败（形状烘焙不出来、坐标异常）都立刻退回原版，绝不吞掉命中。
 */
@Mixin(net.minecraft.world.entity.projectile.ProjectileUtil.class)
public class ProjectileUtilMixin {

    /** 缓存的形状模板；烘焙失败后不再重试。 */
    @Unique
    private static RigTemplate kinetic$template;
    @Unique
    private static boolean kinetic$templateFailed;

    /**
     * 复刻原版循环，只把玩家那一路换成形状求交。
     *
     * <p>替换整个方法是刻意的：原版把"选最近"的逻辑和 AABB 求交缠在一起，
     * 用 @Redirect 只能改其中一步、拿不到实体上下文。
     */
    @Inject(method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("HEAD"), cancellable = true)
    private static void kinetic$shapeAwareHitResult(Level level, Entity shooter, Vec3 start, Vec3 end,
                                                    AABB box, Predicate<Entity> filter, float inflate,
                                                    CallbackInfoReturnable<EntityHitResult> cir) {
        try {
            Entity bestEntity = null;
            Vec3 bestHit = null;
            double bestDist = Double.MAX_VALUE;
            boolean anyPlayer = false;

            for (Entity candidate : level.getEntities(shooter, box, filter)) {
                if (!(candidate instanceof Player player)) {
                    continue;
                }
                // 姿态守卫：形状层现在只有"站立"这一副骨架。
                // 蹲下/游泳/爬行时玩家包围盒高度不是 1.8，若继续用站立形状，
                // 就会出现"趴着的人顶着站立的箱子"——打到空气也算中，正是要消灭的症状。
                // 这种情况下整个方法退回原版，宁可粗糙也不能错。
                if (!kinetic$matchesStanding(player)) {
                    return; // 姿态不认识（蹲下/游泳/爬行）：整体退回原版
                }
                anyPlayer = true;
                HitRig rig = kinetic$rig();
                if (rig == null) {
                    return; // 形状烘焙失败：退回原版
                }
                Vec3 localStart = kinetic$toLocal(player, start);
                Vec3 localEnd = kinetic$toLocal(player, end);
                boolean hit = rig.raycastSegment(localStart.x, localStart.y, localStart.z,
                        localEnd.x, localEnd.y, localEnd.z);
                Vec3 worldHit = null;
                if (hit) {
                    // HitRig 只暴露参数 t，命中点由局部射线上插值得到。
                    double t = rig.hitT();
                    Vec3 localHit = localStart.add(localEnd.subtract(localStart).scale(t));
                    worldHit = kinetic$toWorld(player, localHit.x, localHit.y, localHit.z);
                } else if (kinetic$contains(rig, localStart)) {
                    // 起点在形状内：与原版一致，判为命中且命中点就是起点。
                    hit = true;
                    worldHit = start;
                }
                if (!hit) {
                    continue;
                }
                double dist = start.distanceToSqr(worldHit);
                if (dist < bestDist) {
                    bestDist = dist;
                    bestEntity = player;
                    bestHit = worldHit;
                }
            }

            if (!anyPlayer) {
                return; // 没有玩家候选，完全交给原版
            }
            cir.setReturnValue(bestEntity == null ? null : new EntityHitResult(bestEntity, bestHit));
        } catch (Throwable t) {
            // 形状层出任何问题都不该让射击失效：退回原版。
        }
    }

    /** 玩家当前姿态是否与"站立"骨架相符（高度 1.8）。 */
    @Unique
    private static boolean kinetic$matchesStanding(Player player) {
        return Math.abs(player.getBbHeight() - 1.8D) < 0.01D;
    }

    @Unique
    private static boolean kinetic$contains(HitRig rig, Vec3 local) {
        return rig.contains(local.x, local.y, local.z);
    }

    /** 世界坐标 → 玩家局部坐标（原点在脚底、按身体朝向反向旋转）。 */
    @Unique
    private static Vec3 kinetic$toLocal(Player player, Vec3 world) {
        Vec3 relative = world.subtract(player.position());
        double yaw = Math.toRadians(-player.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        return new Vec3(relative.x * cos - relative.z * sin, relative.y,
                relative.x * sin + relative.z * cos);
    }

    /** 局部坐标 → 世界坐标。 */
    @Unique
    private static Vec3 kinetic$toWorld(Player player, double x, double y, double z) {
        double yaw = Math.toRadians(player.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        return new Vec3(player.getX() + x * cos - z * sin, player.getY() + y,
                player.getZ() + x * sin + z * cos);
    }

    @Unique
    private static HitRig kinetic$rig() {
        if (kinetic$templateFailed) {
            return null;
        }
        if (kinetic$template == null) {
            kinetic$template = BuiltinRig.baked();
            if (kinetic$template == null) {
                kinetic$templateFailed = true;
                return null;
            }
        }
        return new HitRigBuilder(kinetic$template).rebuild();
    }
}
