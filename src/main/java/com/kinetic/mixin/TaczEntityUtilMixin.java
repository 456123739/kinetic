package com.kinetic.mixin;

import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitShapeProbe;
import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * TaCZ 枪弹的窄相位：用逐骨骼形状**替换** AABB 判定。
 *
 * <p>注入点是公开的 {@code EntityUtil.findEntityOnPath}（TAIL）。
 * 实测 {@code getHitResult}（protected）虽然签名匹配却注入不生效，而本方法可以——
 * 这是用探针验证过的（注入计数 0 vs 1000）。
 *
 * <p>替换语义：
 * <ul>
 *   <li>TaCZ 返回 null，但形状覆盖某个玩家 → 补一个命中（找回 AABB 漏掉的头顶/手臂/趴下腿）；</li>
 *   <li>TaCZ 返回了玩家，但形状不覆盖 → 否决（去掉 AABB 多出来的命中）。</li>
 * </ul>
 * 姿态不支持、结果类型构造失败、任何异常 → 保持 TaCZ 原结果。
 */
@Pseudo
@Mixin(targets = "com.tacz.guns.util.EntityUtil")
public class TaczEntityUtilMixin {

    private static Constructor<?> kinetic$ctor;
    private static Method kinetic$getEntity;
    private static boolean kinetic$reflectFailed;

    @Inject(method = "findEntityOnPath", at = @At("TAIL"), cancellable = true, require = 0, remap = false)
    private static void kinetic$shapePhase(Projectile projectile, Vec3 start, Vec3 end,
                                           CallbackInfoReturnable<Object> cir) {
        if (HitShapeToggle.disabled) {
            return;
        }
        try {
            Object original = cir.getReturnValue();
            AABB box = projectile.getBoundingBox().expandTowards(end.subtract(start)).inflate(1.0);

            Entity probeEntity = original != null ? kinetic$entityOf(original) : null;
            if (probeEntity instanceof Player probePlayer) {
                HitShapeProbe.lastBranch = (original != null ? "orig-hit" : "orig-null")
                        + "/pose=" + ProjectilePlayerHitQuery.supportedPose(probePlayer)
                        + "/yaw=" + probePlayer.yBodyRot;
            } else {
                HitShapeProbe.lastBranch = (original != null ? "orig-hit" : "orig-null");
            }
            if (original != null) {
                Entity hit = kinetic$entityOf(original);
                if (hit instanceof Player player
                        && ProjectilePlayerHitQuery.supportedPose(player)
                                != ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
                    HitRig vetoRig = ProjectilePlayerHitQuery.raycastPlayer(player,
                            ProjectilePlayerHitQuery.supportedPose(player), start, end, 0.0, false);
                    HitShapeProbe.lastBranch += vetoRig == null ? "/veto" : "/keep";
                    if (vetoRig == null) {
                        cir.setReturnValue(null);
                    }
                }
                return;
            }

            // 原结果为 null：形状可能覆盖 AABB 打不到的部位
            Entity best = null;
            Vec3 bestPoint = null;
            boolean bestHead = false;
            double bestDist = Double.MAX_VALUE;
            HitShapeProbe.lastCandidateCount++;
            int scanned = 0;
            StringBuilder names = new StringBuilder();
            for (Entity candidate : projectile.level().getEntities(projectile, box, e -> true)) {
                if (!(candidate instanceof Player player)) {
                    continue;
                }
                scanned++;
                names.append(player.getName().getString()).append("@")
                        .append(String.format("%.1f,%.1f,%.1f", player.getX(), player.getY(), player.getZ()))
                        .append(" | ");
                var pose = ProjectilePlayerHitQuery.supportedPose(player);
                if (pose == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
                    continue;
                }
                HitRig rig = ProjectilePlayerHitQuery.raycastPlayer(player, pose, start, end, 0.0, false);
                if (rig == null) {
                    continue;
                }
                // 诊断：在循环内记录候选的姿态/朝向/命中参数（外面拿不到 player）。
                HitShapeProbe.lastBranch = "cand/pose=" + pose + "/yaw=" + player.yBodyRot
                        + "/t=" + String.format("%.3f", rig.hitT())
                        + "/part=" + rig.hitPart()
                        + "/pos=" + player.getX() + "," + player.getY() + "," + player.getZ();
                double d = rig.hitT();
                if (d < bestDist) {
                    bestDist = d;
                    best = player;
                    bestPoint = ProjectilePlayerHitQuery.worldHit(start, end, rig.hitFraction());
                    bestHead = rig.hitPart() == HitPart.HEAD;
                }
            }
            HitShapeProbe.lastBranch += (best != null ? "/add-hit" : "/add-none")
                    + "/scanned=" + scanned + "/who=" + names;
            if (best != null) {
                Constructor<?> ctor = kinetic$constructor();
                if (ctor != null) {
                    cir.setReturnValue(ctor.newInstance(best, bestPoint, bestHead));
                }
            }
        } catch (Throwable t) {
            HitShapeProbe.lastError = t.toString();
        }
    }

    private static Entity kinetic$entityOf(Object result) throws Exception {
        if (kinetic$getEntity == null) {
            kinetic$getEntity = result.getClass().getMethod("getEntity");
        }
        return (Entity) kinetic$getEntity.invoke(result);
    }

    private static Constructor<?> kinetic$constructor() {
        if (kinetic$reflectFailed) {
            return null;
        }
        if (kinetic$ctor == null) {
            try {
                Class<?> type = Class.forName("com.tacz.guns.entity.EntityKineticBullet$EntityResult");
                kinetic$ctor = type.getConstructor(Entity.class, Vec3.class, boolean.class);
            } catch (Throwable t) {
                kinetic$reflectFailed = true;
                return null;
            }
        }
        return kinetic$ctor;
    }
}
