package com.kinetic.event;

import com.kinetic.Kinetic;
import com.kinetic.command.RootCommand;
import com.kinetic.model.service.ServerModelService;
import com.kinetic.network.ClientCommandHooks;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.synchronization.SuggestionProviders;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.stream.Collectors;

@Mod.EventBusSubscriber
@SuppressWarnings("removal")
public final class CommandRegistry {
    public static final SuggestionProvider<CommandSourceStack> ALL_MODELS = SuggestionProviders.register(new ResourceLocation(Kinetic.MOD_ID, "models"), (source, builder) -> {
        if (source.getSource() instanceof SharedSuggestionProvider) {
            var paths = ServerModelService.current().flatMap(ServerModelService::catalog)
                    .map(snapshot -> snapshot.models().values().stream()
                            .map(handle -> handle.location().path().value()).distinct()
                            .map(CommandRegistry::filterSuggestionStr).toList()).orElse(List.of());
            return SharedSuggestionProvider.suggest(paths, builder);
        } else {
            return Suggestions.empty();
        }
    });

    public static final SuggestionProvider<CommandSourceStack> ALL_ANIMATIONS = SuggestionProviders.register(new ResourceLocation(Kinetic.MOD_ID, "animations"), ClientCommandHooks::suggestAnimations);

    public static final SuggestionProvider<CommandSourceStack> ALL_TEXTURES = SuggestionProviders.register(new ResourceLocation(Kinetic.MOD_ID, "textures"), (source, builder) -> {
        if (source.getSource() instanceof SharedSuggestionProvider) {
            String modelPath = source.getArgument("model_path", String.class);
            var model = ServerModelService.current().flatMap(ServerModelService::catalog)
                    .flatMap(snapshot -> snapshot.findPath(modelPath));
            if (model.isPresent()) {
                List<String> textures = model.get().representation().view().getPlayer().getTextureNames().stream()
                        .sorted()
                        .map(CommandRegistry::filterSuggestionStr).collect(Collectors.toList());
                textures.add(0, "-");
                return SharedSuggestionProvider.suggest(textures, builder);
            }
        }
        return Suggestions.empty();
    });

    @SubscribeEvent
    public static void onServerStaring(RegisterCommandsEvent event) {
        if (!Kinetic.isAvailable()) {
            RootCommand.registerPlaceholder(event.getDispatcher());
            return;
        }

        RootCommand.register(event.getDispatcher());
    }

    private static String filterSuggestionStr(String str) {
        if (str.chars().allMatch(c -> StringReader.isAllowedInUnquotedString((char) c))) {
            return str;
        }
        return String.format("\"%s\"", str.replace("\"", "\\\"").replace("'", "\\'"));
    }
}
