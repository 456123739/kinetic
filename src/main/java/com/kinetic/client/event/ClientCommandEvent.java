package com.kinetic.client.event;

import com.kinetic.client.command.ClientRootCommand;
import com.kinetic.model.service.ClientModelService;
import com.kinetic.network.ClientCommandHooks;
import com.google.common.collect.Sets;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(value = Dist.CLIENT)
public final class ClientCommandEvent {
    private ClientCommandEvent() {
    }

    @SubscribeEvent
    public static void registerCommands(RegisterCommandsEvent event) {
        ClientRootCommand.register(event.getDispatcher());
    }

    public static void installSuggestions() {
        ClientCommandHooks.install((source, builder) -> {
            if (!(source.getSource() instanceof SharedSuggestionProvider)) {
                return Suggestions.empty();
            }
            try {
                var main = ClientModelService.instance().defaultRenderTarget()
                        .playerResources().animations();
                var animations = Sets.<String>newHashSet();
                animations.addAll(main.keySet().stream().map(ClientCommandEvent::quote).toList());
                animations.add("stop");
                return SharedSuggestionProvider.suggest(animations, builder);
            } catch (RuntimeException failure) {
                return Suggestions.empty();
            }
        });
    }

    private static String quote(String value) {
        return value.chars().allMatch(c -> com.mojang.brigadier.StringReader
                .isAllowedInUnquotedString((char) c))
                ? value : String.format("\"%s\"", value.replace("\"", "\\\"")
                .replace("'", "\\'"));
    }
}
