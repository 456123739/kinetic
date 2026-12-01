package com.kinetic.taczaddon;

import java.util.List;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Loads the render hook only for a compatible Kinetic + TaCZ client installation. */
public final class TaczAddonMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LogManager.getLogger("Kinetic TaCZ Addon");
    private static final String LEGACY_MESH_CLASS = "com.kinetic.client.compat.tacz.mesh.TaczPartMesh";

    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return true; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName,
                                   IMixinInfo mixinInfo) { }
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName,
                                    IMixinInfo mixinInfo) { }

    @Override
    public List<String> getMixins() {
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return List.of();
        }
        var loading = LoadingModList.get();
        if (loading == null || !isLoaded(loading, "kinetic") || !isSupportedTacz(loading)) {
            return List.of();
        }
        if (!mixinExtrasPresent()) {
            LOGGER.warn("MixinExtras is unavailable from the Kinetic host; leaving TaCZ's original renderer untouched.");
            return List.of();
        }
        if (legacyMeshPresent()) {
            LOGGER.error("Legacy Kinetic TaCZ mesh code is still present. "
                    + "The addon will not register its mixin, preventing double rendering.");
            return List.of();
        }
        return List.of("BedrockModelPartGeometryMixin");
    }

    private static boolean isLoaded(LoadingModList loading, String modId) {
        return loading.getModFileById(modId) != null;
    }

    private static boolean isSupportedTacz(LoadingModList loading) {
        var file = loading.getModFileById("tacz");
        if (file == null) {
            return false;
        }
        return "1.2.0-hotfix".equals(file.versionString());
    }

    private static boolean mixinExtrasPresent() {
        return TaczAddonMixinPlugin.class.getClassLoader().getResource(
                "com/llamalad7/mixinextras/injector/v2/WrapWithCondition.class") != null;
    }

    private static boolean legacyMeshPresent() {
        String resource = LEGACY_MESH_CLASS.replace('.', '/') + ".class";
        return TaczAddonMixinPlugin.class.getClassLoader().getResource(resource) != null;
    }
}
