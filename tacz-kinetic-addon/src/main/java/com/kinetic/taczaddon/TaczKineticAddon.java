package com.kinetic.taczaddon;

import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.common.Mod;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Standalone client addon for the TaCZ static part mesh optimization. */
@Mod(TaczKineticAddon.MOD_ID)
public final class TaczKineticAddon {
    public static final String MOD_ID = "kinetic_tacz";
    public static final Logger LOGGER = LogManager.getLogger("Kinetic TaCZ Addon");
    public static final TaczAddonConfig CONFIG = new TaczAddonConfig();

    public TaczKineticAddon() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, CONFIG.spec());
    }
}
