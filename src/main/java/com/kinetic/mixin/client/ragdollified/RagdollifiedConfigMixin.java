package com.kinetic.mixin.client.ragdollified;

import com.kinetic.client.playerragdoll.PlayerRagdollCompat;
import com.raiiiden.ragdollified.config.RagdollifiedConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 玩家自研布娃娃物理接管玩家死亡时，让 Ragdollified 的玩家布娃娃让位。
 *
 * <p>Ragdollified 在所有生成入口（服务端 {@code PhysicsHooks}、客户端 {@code ClientDeathHandler}、
 * 客户端管理器）都先问 {@code isRagdollEnabledFor(mobType, isPlayer, dimension)}。这里在它返回
 * 之前对玩家返回 {@code false}，于是同一位玩家不会出现「Ragdollified 的六刚体布娃娃 + KINETIC
 * 的十五刚体布娃娃」两具尸体。怪物布娃娃不受影响，仍由 Ragdollified 处理。
 *
 * <p>{@code require = 0}：Ragdollified 换版本改了方法签名时这条静默失效，只退回两侧各画一具
 * 的旧行为，不会让启动失败。{@code remap = false}：参数签名是模组自身的方法。
 */
@Mixin(value = RagdollifiedConfig.class, remap = false)
public class RagdollifiedConfigMixin {
    @Inject(method = "isRagdollEnabledFor(Ljava/lang/String;ZLjava/lang/String;)Z",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void kinetic$playersWithOwnPhysicsAreNotRagdollified(
            String entityId, boolean isPlayer, String dimensionId,
            CallbackInfoReturnable<Boolean> callback) {
        if (isPlayer && PlayerRagdollCompat.ownsPlayerDeaths()) {
            callback.setReturnValue(false);
        }
    }
}
