package com.kinetic.mixin;

import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 近战：把"客户端用 AABB 选中目标"收敛成"必须真的打中模型"。
 *
 * <p>原版近战没有服务端射线——{@code Player.attack} 直接相信客户端选中的 target，
 * 只校验距离。所以对着模型的边角空气挥刀也会造成伤害。这里在动手前用攻击者视线射线
 * 测目标的逐骨骼形状，打不到就取消本次攻击。
 *
 * <p>只对**玩家目标**生效；非玩家（猪、盔甲架等）与原版一致。姿态不支持或形状不可用
 * 一律放行，避免把合法攻击误判成落空。
 */
@Mixin(Player.class)
public class MeleeAttackMixin {

    @Inject(method = "attack(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void kinetic$shapeGate(Entity target, CallbackInfo ci) {
        if (HitShapeToggle.disabled) {
            return;
        }
        if (!(target instanceof Player victim)) {
            return;
        }
        try {
            if (!ProjectilePlayerHitQuery.meleeCovers((Player) (Object) this, victim)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // 任何异常都放行，保持原版行为。
        }
    }
}
