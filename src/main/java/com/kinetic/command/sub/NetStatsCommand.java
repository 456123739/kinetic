package com.kinetic.command.sub;

import com.kinetic.network.NetworkTrafficStats;
import com.kinetic.util.CommandUtil;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/** Prints the process-local KINETIC frame counters; measurement only, no policy. */
public final class NetStatsCommand {
    private NetStatsCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> get() {
        return Commands.literal("netstats")
                .requires(source -> CommandUtil.hasPermission(source, 2))
                .executes(context -> {
                    context.getSource().sendSuccess(
                            () -> Component.literal(NetworkTrafficStats.format()), false);
                    return Command.SINGLE_SUCCESS;
                });
    }
}
