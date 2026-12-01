package com.kinetic.client.event;

import com.kinetic.Kinetic;
import com.kinetic.capability.ClientLazyCapabilityProvider;
import com.kinetic.capability.PlayerAnimatableCapability;
import com.kinetic.capability.PlayerAnimatableCapabilityProvider;
import com.kinetic.capability.ProjectileAnimatableCapability;
import com.kinetic.capability.ProjectileAnimatableCapabilityProvider;
import com.kinetic.capability.VehicleAnimatableCapability;
import com.kinetic.capability.VehicleAnimatableCapabilityProvider;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(value = Dist.CLIENT)
public final class ClientCapabilityEvent {
    private static final ResourceLocation ANIMATABLE = new ResourceLocation(Kinetic.MOD_ID, "animatable");
    private static final ResourceLocation PROJECTILE_ANIMATABLE = new ResourceLocation(Kinetic.MOD_ID, "projectile_animatable");
    private static final ResourceLocation VEHICLE_ANIMATABLE = new ResourceLocation(Kinetic.MOD_ID, "vehicle_animatable");
    private static final ResourceLocation CLIENT_LAZY = new ResourceLocation(Kinetic.MOD_ID, "client_lazy");

    private ClientCapabilityEvent() {
    }

    @SubscribeEvent
    public static void onAttach(AttachCapabilitiesEvent<Entity> event) {
        if (!Kinetic.isAvailable() || !event.getObject().level().isClientSide()) {
            return;
        }
        var entity = event.getObject();
        if (entity instanceof AbstractClientPlayer player
                && !event.getCapabilities().containsKey(ANIMATABLE)) {
            event.addCapability(ANIMATABLE, new PlayerAnimatableCapabilityProvider(player));
            return;
        }
        if (event.getCapabilities().containsKey(CLIENT_LAZY)) {
            return;
        }
        var vehicle = new VehicleAnimatableCapabilityProvider(entity);
        event.addCapability(VEHICLE_ANIMATABLE, vehicle);
        ProjectileAnimatableCapabilityProvider projectile = null;
        if (entity instanceof Projectile value) {
            projectile = new ProjectileAnimatableCapabilityProvider(value);
            event.addCapability(PROJECTILE_ANIMATABLE, projectile);
        }
        event.addCapability(CLIENT_LAZY, new ClientLazyCapabilityProvider(vehicle, projectile));
    }
}
