package com.kinetic.network.forge;

import com.kinetic.capability.ProjectileModelInfoCapability;
import com.kinetic.capability.VehicleModelInfoCapability;
import com.kinetic.network.protocol.ModelReferenceCodec;
import com.kinetic.proto.network.EntityRef;
import com.kinetic.proto.network.MolangVariable;
import com.kinetic.proto.network.ProjectileModelState;
import com.kinetic.proto.network.VehicleModelState;
import it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap;
import java.util.function.Consumer;

public final class MinecraftStateHandler {
    private MinecraftStateHandler() {
    }

    public static ProjectileModelState projectile(
            int entityId, ProjectileModelInfoCapability capability) {
        var message = ProjectileModelState.newBuilder()
                .setEntity(EntityRef.newBuilder()
                        .setEntityId(entityId).build())
                .setModel(ModelReferenceCodec.create(capability.getOwnerModelHash(), null));
        addVariables(message::addMolangVariables, capability.getMolangVarsServerBound());
        return message.build();
    }

    public static VehicleModelState vehicle(
            int entityId, VehicleModelInfoCapability capability) {
        var message = VehicleModelState.newBuilder()
                .setEntity(EntityRef.newBuilder()
                        .setEntityId(entityId).build())
                .setModel(ModelReferenceCodec.create(capability.getOwnerModelHash(), null));
        addVariables(message::addMolangVariables, capability.getMolangVarsServerBound());
        return message.build();
    }

    private static void addVariables(
            Consumer<MolangVariable> variableConsumer,
            Object2FloatOpenHashMap<String> variables) {
        variables.object2FloatEntrySet().fastForEach(entry -> variableConsumer.accept(
                MolangVariable.newBuilder()
                        .setName(entry.getKey())
                        .setValue(entry.getFloatValue()).build()));
    }

}
