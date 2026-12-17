package com.kinetic.mixin.client.ragdollified;

import com.kinetic.client.playerragdoll.PlayerRagdollCompat;
import com.raiiiden.ragdollified.network.RagdollSpawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 服务端（未装 KINETIC 的专用服务器）仍可能发来玩家布娃娃的生成包；玩家侧由 KINETIC 自研
 * 物理接管时把这包丢掉，避免两具尸体。
 */
@Mixin(value = RagdollSpawnPacket.class, remap = false)
public class RagdollSpawnPacketMixin {
    @Inject(method = "handleClient(Lcom/raiiiden/ragdollified/network/RagdollSpawnPacket;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void kinetic$dropPlayerSpawn(RagdollSpawnPacket message, CallbackInfo callback) {
        if (PlayerRagdollCompat.ownsPlayerDeaths()
                && ((RagdollSpawnPacketAccessor) message).kinetic$isPlayer()) {
            callback.cancel();
        }
    }
}
