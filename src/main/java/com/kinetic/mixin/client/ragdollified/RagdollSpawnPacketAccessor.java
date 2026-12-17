package com.kinetic.mixin.client.ragdollified;

import com.raiiiden.ragdollified.network.RagdollSpawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读 RagdollSpawnPacket 的 isPlayer 私有字段（1.2.2 没有公开的 getter）。 */
@Mixin(value = RagdollSpawnPacket.class, remap = false)
public interface RagdollSpawnPacketAccessor {
    @Accessor("isPlayer")
    boolean kinetic$isPlayer();
}
