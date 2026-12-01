package com.kinetic.taczaddon;

import net.minecraftforge.common.ForgeConfigSpec;

/** Client-only controls for the optional static TaCZ part mesh cache. */
public final class TaczAddonConfig {
    private final ForgeConfigSpec spec;
    public final ForgeConfigSpec.BooleanValue staticMesh;

    TaczAddonConfig() {
        var builder = new ForgeConfigSpec.Builder();
        builder.comment(
                "TaCZ static part mesh cache. Enabled automatically by this addon.",
                "If a render path, animated pose, upload, or draw is unsupported, TaCZ's original path is used.",
                "Disable this option to turn the optimization off without removing the addon.").push("rendering");
        staticMesh = builder.define("staticGunMesh", true);
        builder.pop();
        spec = builder.build();
    }

    public ForgeConfigSpec spec() {
        return spec;
    }
}
