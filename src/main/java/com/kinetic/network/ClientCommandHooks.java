package com.kinetic.network;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;

/** Common-side bridge for client-owned command suggestions. */
public final class ClientCommandHooks {
    private static final SuggestionProvider<CommandSourceStack> EMPTY =
            (context, builder) -> Suggestions.empty();
    private static volatile SuggestionProvider<CommandSourceStack> animations = EMPTY;

    private ClientCommandHooks() {
    }

    public static void install(SuggestionProvider<CommandSourceStack> provider) {
        animations = provider == null ? EMPTY : provider;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static java.util.concurrent.CompletableFuture<Suggestions> suggestAnimations(
            CommandContext<net.minecraft.commands.SharedSuggestionProvider> context,
            SuggestionsBuilder builder) {
        try {
            return animations.getSuggestions((CommandContext) context, builder);
        } catch (CommandSyntaxException | RuntimeException failure) {
            return Suggestions.empty();
        }
    }
}
