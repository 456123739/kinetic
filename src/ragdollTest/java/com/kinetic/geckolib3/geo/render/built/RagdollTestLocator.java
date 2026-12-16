package com.kinetic.geckolib3.geo.render.built;

import net.minecraft.resources.ResourceLocation;

/** Test-only locator type so real built-in geo models can be baked without a Minecraft client. */
public final class RagdollTestLocator {
    private static GeoLocatorType type;

    private RagdollTestLocator() {
    }

    public static synchronized GeoLocatorType type() {
        if (type == null) {
            type = new GeoLocatorType(new ResourceLocation("kinetic-test", "ragdoll_offline")) { };
        }
        return type;
    }
}
