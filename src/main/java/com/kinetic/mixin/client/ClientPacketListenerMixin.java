package com.kinetic.mixin.client;

import com.kinetic.client.playerragdoll.PlayerRagdollCompat;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 客户端爆炸包 → 玩家布娃娃的爆炸冲量。
 *
 * <p>注入在 {@code RETURN} 而不是 {@code HEAD}：原方法第一行才做
 * {@code PacketUtils.ensureRunningOnSameThread}，HEAD 时可能还在网络线程上；到 RETURN 时
 * 已经回到客户端主线程。
 */
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
    @Inject(method = "handleExplosion(Lnet/minecraft/network/protocol/game/ClientboundExplodePacket;)V",
            at = @At("RETURN"), require = 0)
    private void kinetic$explodePlayerRagdolls(ClientboundExplodePacket packet, CallbackInfo callback) {
        PlayerRagdollCompat.explosion(packet.getX(), packet.getY(), packet.getZ(), packet.getPower());
    }
}
