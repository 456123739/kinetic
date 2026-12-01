package com.kinetic.client;

import com.kinetic.Kinetic;
import net.minecraft.client.Minecraft;

/** Client-only presentation hooks kept out of the common mod entrypoint. */
public final class ClientKineticHooks {
    private ClientKineticHooks() {
    }

    public static void sendUnavailableMessage() {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendSystemMessage(Kinetic.getUnavailableMessage());
        }
    }
}
