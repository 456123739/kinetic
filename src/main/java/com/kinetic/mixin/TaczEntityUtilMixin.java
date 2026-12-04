package com.kinetic.mixin;

import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TaCZ 枪弹的命中校正。
 *
 * <p>TaCZ 不走原版 {@code ProjectileUtil}（已从字节码实证：它用
 * {@code EntityUtil.findEntityOnPath → getHitResult}），所以 {@link ProjectileUtilMixin}
 * 覆盖不到它，必须单独处理。
 *
 * <p><b>策略：只删不减，绝不新增命中。</b>形状判定落空时返回 null（取消这次命中）；
 * 形状判定命中时不干预，让 TaCZ 按自己的 AABB 逻辑继续算。
 * 这样最坏情况是"回到原版行为"，不会出现"形状说中了、TaCZ 却没算"的不一致，
 * 也不会因为形状略小而把本来能打中的子弹判掉——那正是用户要求避免的症状。
 *
 * <p>该可选 Mixin 已注册进 {@code kinetic.mixins.json}，但目前没有 TaCZ 运行时注入与端到端结果的验收记录。
 *
 * <p>P1-1 的处理（已修）：TaCZ 的 {@code getHitResult} 用的是
 * {@code HitboxHelper.getFixedBoundingBox(target, shooter)}——玩家箱按速度回退
 * （{@code move(velocity.scale(-5.0))}），并且维护历史 AABB 队列做延迟补偿。
 * 本 mixin 用当前静止形状去判，对移动中的玩家会在**不同参考系**上比较，从而误删命中。
 *
 * <p>因此加**静止守卫**：只有玩家速度接近 0 时才允许形状否决；移动中的玩家一律交回 TaCZ。
 * 依据是延迟补偿只在移动时才有意义——静止玩家的历史箱等于当前箱，两个参考系重合，
 * 此时形状否决是安全的；一旦移动，参考系分离，任何否决都可能误删。
 *
 * <p>这会让"移动中的空气命中"仍然保留（宁可少管，不可误删），
 * 与"不出现打到模型却没有伤害"的总体要求一致。
 */
@Pseudo
@Mixin(targets = "com.tacz.guns.util.EntityUtil")

public class TaczEntityUtilMixin {

    /**
     * 只拦"打到空气"的那一种：形状判定不命中就取消。
     *
     * <p>目标方法签名（TaCZ 1.2.0）：
     * {@code protected static EntityResult getHitResult(Projectile, Entity, Vec3, Vec3)}
     */
    @Inject(method = "getHitResult", at = @At("HEAD"), cancellable = true, require = 0)
    private static void kinetic$rejectAirHits(net.minecraft.world.entity.projectile.Projectile projectile, Entity target,
                                              Vec3 start, Vec3 end,
                                              CallbackInfoReturnable<Object> cir) {
        if (HitShapeToggle.disabled) {
            return;
        }
        try {
            if (!(target instanceof Player player)) {
                return; // 只对玩家生效
            }
            if (Math.abs(player.getBbHeight() - 1.8D) > 0.01D) {
                return; // 姿态不符，交给 TaCZ 原逻辑
            }
            if (player.getPose() != Pose.STANDING || player.isPassenger()
                    || player.isSwimming() || player.isFallFlying()) {
                return; // 只允许当前已验证的站姿
            }
            ProjectilePlayerHitQuery.SupportedPose pose =
                    ProjectilePlayerHitQuery.supportedPose(player);
            if (pose != ProjectilePlayerHitQuery.SupportedPose.STANDING) {
                return;
            }
            // 静止守卫：移动中的玩家 TaCZ 用历史 AABB 做延迟补偿，参考系与本形状不同，
            // 任何否决都可能误删命中，因此只在速度≈0 时接管。
            if (player.getDeltaMovement().lengthSqr() > 1.0E-4) {
                return;
            }
            HitRig rig = ProjectilePlayerHitQuery.raycastPlayer(
                    player, pose, start, end, 0.0, false);
            if (rig == null) {
                cir.setReturnValue(null); // 形状说没打中 → 取消
            }
        } catch (Throwable ignored) {
            // 任何异常都不干预，保持 TaCZ 原行为
        }
    }

}
