package com.kinetic.network.forge;

import com.kinetic.capability.PlayerAnimatableCapabilityProvider;
import com.kinetic.model.service.ClientModelService;
import com.kinetic.network.protocol.ModelReferenceCodec;
import com.kinetic.network.protocol.PlayerStateValidator;
import com.kinetic.proto.network.PlayerStateUpdate;
import com.kinetic.proto.network.StateWriteMode;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** Client-side receiver for authoritative player-state updates. */
@OnlyIn(Dist.CLIENT)
public final class ClientPlayerStateHandler {
    private ClientPlayerStateHandler() {
    }

    public static void handleUpdate(PlayerStateUpdate update,
                                    Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        if (!PlayerStateValidator.validUpdate(update)) {
            context.setPacketHandled(true);
            return;
        }
        var connection = context.getNetworkManager();
        context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(
                connection, () -> applyClientUpdate(update)));
        context.setPacketHandled(true);
    }

    private static void applyClientUpdate(PlayerStateUpdate update) {
        var entityId = update.subject().entityId();
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(entityId) instanceof Player player)) {
            return;
        }
        player.getCapability(PlayerAnimatableCapabilityProvider.CAP).ifPresent(capability -> {
            var full = update.mode() == StateWriteMode.STATE_WRITE_MODE_FULL;
            var reference = update.hasModel() ? update.modelUnsafe().model() : null;
            var authoritativeModelHash = reference != null
                    ? ModelReferenceCodec.read(reference) : null;
            var builtinSlim = reference != null && ModelReferenceCodec.readBuiltinSlim(reference);
            var service = ClientModelService.instance();
            var appliedModelHash = update.hasModel()
                    ? PlayerStateHandler.appliedPlayerModelHash(
                    authoritativeModelHash, service.defaultRenderTarget().modelHash(),
                    service.slimPlayerModelHash(), builtinSlim)
                    : null;
            if (full) {
                capability.getStateTracker().reset();
            }
            if (update.hasModel()) {
                var model = update.modelUnsafe();
                if (appliedModelHash != null) {
                    ClientSessionRuntime.ensureActivated(appliedModelHash);
                }
                capability.updateModelAndTexture(appliedModelHash, model.textureId());
                capability.setDisabled(model.disabled());
            }
            capability.getStateTracker().updateProtocolState(
                    update.hasGameplay() ? update.gameplayUnsafe() : null,
                    update.hasEffects() ? update.effectsUnsafe() : null,
                    full);
            if (update.hasAnimation()) {
                if (update.animationUnsafe().hasStopped()) {
                    capability.stopExtraAnimation();
                } else {
                    capability.playExtraAnimation(update.animationUnsafe().animationId());
                }
            } else if (full) {
                capability.stopExtraAnimation();
            }
            var roaming = PlayerStateHandler.roamingApplication(update);
            if (roaming != null) {
                if (roaming.modelKey() == null) {
                    capability.clearRoamingVars();
                } else if (roaming.full()) {
                    capability.resetRoamingVars(roaming.modelKey(), roaming.values());
                } else {
                    capability.updateRemoteRoamingVars(roaming.modelKey(), roaming.values());
                }
            }
            if (full && player == Minecraft.getInstance().player) {
                ClientProtocolGateway.acceptAuthoritativeFull(authoritativeModelHash,
                        PlayerStateHandler.selfFullRoamingKey(update, appliedModelHash));
            }
        });
    }

}
