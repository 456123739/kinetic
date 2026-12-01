package com.kinetic.network.forge;

import com.kinetic.capability.ClientLazyCapabilityProvider;
import com.kinetic.model.domain.Hash256;
import com.kinetic.network.protocol.ModelReferenceCodec;
import com.kinetic.proto.network.MolangVariable;
import com.kinetic.proto.network.ProjectileModelState;
import com.kinetic.proto.network.VehicleModelState;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import java.util.function.Supplier;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;
import com.kinetic.client.event.EntityLoadEvent;

/** Client-only receiver for server-published projectile and vehicle state. */
@OnlyIn(Dist.CLIENT)
public final class ClientMinecraftStateHandler {
    private ClientMinecraftStateHandler() {
    }

    public static void handleProjectile(ProjectileModelState message,
                                       Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        if (!ModelReferenceCodec.valid(message.model())) {
            context.setPacketHandled(true);
            return;
        }
        var modelHash = ModelReferenceCodec.read(message.model());
        var variables = clientVariables(message.molangVariables());
        var connection = context.getNetworkManager();
        context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection,
                () -> EntityLoadEvent.executeOnEntity(message.entity().entityId(),
                        entity -> applyProjectile(entity, modelHash, variables))));
        context.setPacketHandled(true);
    }

    public static void handleVehicle(VehicleModelState message,
                                     Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        if (!ModelReferenceCodec.valid(message.model())) {
            context.setPacketHandled(true);
            return;
        }
        var modelHash = ModelReferenceCodec.read(message.model());
        var variables = clientVariables(message.molangVariables());
        var connection = context.getNetworkManager();
        context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection,
                () -> EntityLoadEvent.executeOnEntity(message.entity().entityId(),
                        entity -> applyVehicle(entity, modelHash, variables))));
        context.setPacketHandled(true);
    }

    private static Int2FloatOpenHashMap clientVariables(Iterable<MolangVariable> variables) {
        var result = new Int2FloatOpenHashMap();
        for (var variable : variables) {
            result.put(com.kinetic.geckolib3.core.molang.util.StringPool
                    .computeIfAbsent(variable.name()), variable.value_());
        }
        return result;
    }

    private static void applyProjectile(Entity entity, Hash256 modelHash,
                                        Int2FloatOpenHashMap variables) {
        entity.getCapability(ClientLazyCapabilityProvider.CAP).ifPresent(capability -> {
            var provider = capability.getProjectileAnimatableCapabilityProvider();
            if (provider == null) {
                return;
            }
            var animatable = provider.initialize();
            animatable.init(modelHash);
            animatable.initRoamingVars(variables);
        });
    }

    private static void applyVehicle(Entity entity, Hash256 modelHash,
                                     Int2FloatOpenHashMap variables) {
        entity.getCapability(ClientLazyCapabilityProvider.CAP).ifPresent(capability -> {
            var provider = capability.getVehicleAnimatableCapabilityProvider();
            if (provider == null) {
                return;
            }
            var animatable = provider.initialize();
            animatable.init(modelHash);
            animatable.initRoamingVars(variables);
        });
    }
}
