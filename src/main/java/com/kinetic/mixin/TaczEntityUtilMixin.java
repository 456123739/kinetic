package com.kinetic.mixin;

import com.kinetic.hitbox.BuiltinRig;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.RigTemplate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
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
 * <p><b>当前状态：未启用（未注册进 kinetic.mixins.json）。</b>
 *
 * <p>已知缺陷 P1-1：TaCZ 的 {@code getHitResult} 取的是
 * {@code HitboxHelper.getFixedBoundingBox(target, shooter)}——玩家箱会按速度回退
 * （{@code move(velocity.scale(-5.0))}），移动时还有历史 AABB 与向上偏移。
 * 本 mixin 却用 {@code player.position()} 的当前静止形状去判，结果是对移动中的玩家
 * **大量误删** TaCZ 本来能命中的子弹。所谓"最坏回到原版"是错的，只会更少命中。
 *
 * <p>启用前必须：把形状查询对齐到与 TaCZ 相同的参考系（同样的速度回退/历史 AABB），
 * 或在 TaCZ 的 AABB 命中前提下只做"形状与该 AABB 的交集仍非空"的弱校验，
 * 并搭出能加载 TaCZ 的最小运行时做端到端验证。
 */
@Pseudo
@Mixin(targets = "com.tacz.guns.util.EntityUtil")
// ⚠️ 未注册进 kinetic.mixins.json：本 mixin 有未修的 P1 缺陷（见类注释），
// 启用会**减少**对移动目标的命中，比不启用更糟。修好并端到端验证后再注册。
public class TaczEntityUtilMixin {

    @Unique
    private static RigTemplate kinetic$taczTemplate;
    @Unique
    private static boolean kinetic$taczFailed;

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
        try {
            if (!(target instanceof Player player)) {
                return; // 只对玩家生效
            }
            if (Math.abs(player.getBbHeight() - 1.8D) > 0.01D) {
                return; // 姿态不符，交给 TaCZ 原逻辑
            }
            HitRig rig = kinetic$rig();
            if (rig == null) {
                return;
            }
            Vec3 localStart = kinetic$toLocal(player, start);
            Vec3 localEnd = kinetic$toLocal(player, end);
            if (!rig.raycastSegment(localStart.x, localStart.y, localStart.z,
                    localEnd.x, localEnd.y, localEnd.z)
                    && !rig.contains(localStart.x, localStart.y, localStart.z)) {
                cir.setReturnValue(null); // 形状说没打中 → 取消
            }
        } catch (Throwable ignored) {
            // 任何异常都不干预，保持 TaCZ 原行为
        }
    }

    @Unique
    private static Vec3 kinetic$toLocal(Player player, Vec3 world) {
        Vec3 relative = world.subtract(player.position());
        double yaw = Math.toRadians(-player.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        return new Vec3(relative.x * cos - relative.z * sin, relative.y,
                relative.x * sin + relative.z * cos);
    }

    @Unique
    private static HitRig kinetic$rig() {
        if (kinetic$taczFailed) {
            return null;
        }
        if (kinetic$taczTemplate == null) {
            kinetic$taczTemplate = BuiltinRig.baked();
            if (kinetic$taczTemplate == null) {
                kinetic$taczFailed = true;
                return null;
            }
        }
        return new HitRigBuilder(kinetic$taczTemplate).rebuild();
    }
}
