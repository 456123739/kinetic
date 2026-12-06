package com.kinetic.mixin;

import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Constructor;

/**
 * TaCZ 枪弹的窄相位：用逐骨骼形状**替换**原版 AABB 判定。
 *
 * <p>为什么必须替换而不是否决：
 * TaCZ 自己的 {@code getHitResult} 用 {@code HitboxHelper.getFixedBoundingBox}（AABB）。
 * 如果只在"形状落空"时否决，实际覆盖就是 {@code AABB ∩ 形状 ≈ AABB}——
 * AABB 漏掉的地方（头顶最上 1/4、手臂外侧、趴下时的腿）永远判不到，
 * 实测表现就是"还是碰撞箱"。必须两边都接管：形状命中就返回命中（补回 AABB 漏的），
 * 形状落空就否决（去掉 AABB 多的）。
 *
 * <p>结果类型是 TaCZ 的 {@code EntityKineticBullet$EntityResult}，用反射构造，
 * 避免在没有 TaCZ 的环境里加载到它的类型。
 */

@Pseudo
@Mixin(targets = "com.tacz.guns.util.EntityUtil")
public class TaczEntityUtilMixin {

    static {
        // 判定用：类被加载 = mixin 至少被 Mixin 框架处理过。
        org.apache.logging.log4j.LogManager.getLogger("kinetic")
                .error("TACZ-MIXIN-CLASS-LOADED");
    }

    /** {@code EntityResult(Entity, Vec3, boolean)} —— 只在首次命中时解析一次。 */
    private static Constructor<?> kinetic$resultCtor;
    private static boolean kinetic$resultCtorFailed;

    // 必须带完整描述符：TaCZ 里同名方法不止一个，只写方法名会匹配失败，
    // 而 require = 0 会把失败**静默吞掉**（实测注入调用次数恒为 0）。
    @Inject(method = "getHitResult(Lnet/minecraft/world/entity/projectile/Projectile;"
            + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;"
            + "Lnet/minecraft/world/phys/Vec3;)Lcom/tacz/guns/entity/EntityKineticBullet$EntityResult;",
            at = @At("HEAD"), cancellable = true, require = 1, remap = false)
    private static void kinetic$shapeNarrowPhase(net.minecraft.world.entity.projectile.Projectile projectile, Entity target,
                                                 Vec3 start, Vec3 end,
                                                 CallbackInfoReturnable<Object> cir) {
        com.kinetic.hitbox.HitShapeProbe.lastCandidateCount++;
        if (HitShapeToggle.disabled) {
            return;
        }
        if (!(target instanceof Player player)) {
            return;
        }
        try {
            ProjectilePlayerHitQuery.SupportedPose pose = ProjectilePlayerHitQuery.supportedPose(player);
            if (pose == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
                return; // 姿态不支持 → 交回 TaCZ
            }
            HitRig hit = ProjectilePlayerHitQuery.raycastPlayer(player, pose, start, end, 0.0, false);
            if (hit == null) {
                cir.setReturnValue(null); // 形状没中 → 否决 AABB 的多余命中
                return;
            }
            Constructor<?> ctor = kinetic$resultConstructor();
            if (ctor == null) {
                return; // 构造不了结果类型 → 交回 TaCZ（宁可不改，也不崩）
            }
            Vec3 world = ProjectilePlayerHitQuery.worldHit(start, end, hit.hitFraction());
            boolean headshot = hit.hitPart() == HitPart.HEAD;
            cir.setReturnValue(ctor.newInstance(player, world, headshot));
        } catch (Throwable t) {
            // 不再静默：记录异常，便于自检区分"注入没跑"与"跑了但抛异常"。
            com.kinetic.hitbox.HitShapeProbe.lastError = t.toString();
        }
    }

    private static Constructor<?> kinetic$resultConstructor() {
        if (kinetic$resultCtorFailed) {
            return null;
        }
        if (kinetic$resultCtor == null) {
            try {
                Class<?> type = Class.forName("com.tacz.guns.entity.EntityKineticBullet$EntityResult");
                kinetic$resultCtor = type.getConstructor(Entity.class, Vec3.class, boolean.class);
            } catch (Throwable t) {
                kinetic$resultCtorFailed = true;
                return null;
            }
        }
        return kinetic$resultCtor;
    }
}
