package com.kinetic.network.forge;

import com.kinetic.Kinetic;
import com.kinetic.capability.PlayerAnimatableCapabilityProvider;
import com.kinetic.capability.StarModelsCapabilityProvider;
import com.kinetic.client.animation.molang.CustomMolangParser;
import com.kinetic.client.compat.touhoulittlemaid.client.TlmClientCompat;
import com.kinetic.geckolib3.core.molang.value.IValue;
import com.kinetic.molang.parser.ParseException;
import com.kinetic.proto.network.StarredModelsSnapshot;
import com.kinetic.proto.network.ExecuteMolangEvent;
import com.kinetic.proto.network.MolangSyncEvent;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;

/** Client-only receiver for server-driven animation and Molang control messages. */
@OnlyIn(Dist.CLIENT)
public final class ClientControlHandler {
    private static final int MAX_MOLANG_TARGETS = 1024;
    private static final int MAX_EXPRESSION_LENGTH = 4096;

    private ClientControlHandler() {
    }

    public static void handleStarredModels(StarredModelsSnapshot message,
                                           Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        var hashes = ControlHandler.readHashSet(message.modelHashes());
        var connection = context.getNetworkManager();
        if (hashes != null) {
            context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection, () -> {
                var player = Minecraft.getInstance().player;
                if (player != null) {
                    player.getCapability(StarModelsCapabilityProvider.STAR_MODELS_CAP)
                            .ifPresent(capability -> capability.setStarModels(hashes));
                }
            }));
        }
        context.setPacketHandled(true);
    }

    public static void handleExecuteMolang(ExecuteMolangEvent message,
                                           Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        if (message.targets().size() <= MAX_MOLANG_TARGETS
                && message.expression().length() <= MAX_EXPRESSION_LENGTH) {
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(
                    connection, () -> executeMolang(message)));
        }
        context.setPacketHandled(true);
    }

    public static void handleMolangSync(MolangSyncEvent message,
                                        Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        if (message.hasSubject() && !message.subject().orElseThrow().hasPlayerId()
                && ControlHandler.validArguments(message.arguments())) {
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection, () -> {
                var level = Minecraft.getInstance().level;
                Entity entity = level == null ? null : level.getEntity(
                        message.subject().orElseThrow().entityId());
                if (entity != null) {
                    entity.getCapability(PlayerAnimatableCapabilityProvider.CAP)
                            .ifPresent(capability -> {
                                var args = new FloatArrayList(message.arguments().size());
                                message.arguments().forEach(args::add);
                                capability.molangSync(args);
                            });
                }
            }));
        }
        context.setPacketHandled(true);
    }

    private static void executeMolang(ExecuteMolangEvent message) {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        for (var target : message.targets()) {
            if (target.hasPlayerId()) {
                continue;
            }
            Entity entity = level.getEntity(target.entityId());
            if (entity instanceof Player player) {
                player.getCapability(PlayerAnimatableCapabilityProvider.CAP).ifPresent(capability -> {
                    try {
                        IValue value = CustomMolangParser.parseSingleExpressionUnsafe(
                                message.expression());
                        capability.executeMolangExp(value, true, false, null);
                    } catch (ParseException error) {
                        Kinetic.LOGGER.error("Failed to execute molang "
                                + message.expression(), error);
                    }
                });
            } else if (TlmClientCompat.isMaid(entity)) {
                TlmClientCompat.handleExecuteMolang(entity, message.expression());
            }
        }
    }
}
