package com.kinetic.client.event;

import com.kinetic.capability.PlayerAnimatableCapability;
import com.kinetic.capability.ProjectileAnimatableCapability;
import com.kinetic.capability.VehicleAnimatableCapability;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.capabilities.RegisterCapabilitiesEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class ClientCapabilityModEvent {
    private ClientCapabilityModEvent() {
    }

    @SubscribeEvent
    public static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.register(PlayerAnimatableCapability.class);
        event.register(ProjectileAnimatableCapability.class);
        event.register(VehicleAnimatableCapability.class);
    }
}
