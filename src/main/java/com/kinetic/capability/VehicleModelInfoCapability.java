package com.kinetic.capability;

import com.kinetic.model.domain.Hash256;
import it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap;
import net.minecraft.nbt.CompoundTag;

import java.util.Objects;

public class VehicleModelInfoCapability {
    private Hash256 modelHash;
    private boolean initialized = false;
    private Object2FloatOpenHashMap<String> molangVarsServerBound = new Object2FloatOpenHashMap<>();
    /** Content of the last applied state; comparison only, never serialized. */
    private Object2FloatOpenHashMap<String> publishedSnapshot = new Object2FloatOpenHashMap<>();

    /** Preserves the original source/binary-compatible mutator contract. */
    public void update(Hash256 modelHash, Object2FloatOpenHashMap<String> molangVarsServerBound) {
        updateIfChanged(modelHash, molangVarsServerBound);
    }

    /** Applies the state and reports whether an outbound state packet is necessary. */
    public boolean updateIfChanged(Hash256 modelHash,
                                   Object2FloatOpenHashMap<String> molangVarsServerBound) {
        Objects.requireNonNull(molangVarsServerBound, "molangVarsServerBound");
        var changed = !initialized || !Objects.equals(this.modelHash, modelHash)
                || !publishedSnapshot.equals(molangVarsServerBound);
        this.modelHash = modelHash;
        this.initialized = true;
        // Keep the original live-reference semantics: callers hand over the roaming store map.
        this.molangVarsServerBound = molangVarsServerBound;
        this.publishedSnapshot = new Object2FloatOpenHashMap<>(molangVarsServerBound);
        return changed;
    }

    public void copyFrom(VehicleModelInfoCapability source) {
        this.modelHash = source.modelHash;
        this.initialized = source.initialized;
        this.molangVarsServerBound = source.molangVarsServerBound;
        this.publishedSnapshot = new Object2FloatOpenHashMap<>(source.publishedSnapshot);
    }

    public Hash256 getOwnerModelHash() {
        return modelHash;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public Object2FloatOpenHashMap<String> getMolangVarsServerBound() {
        return molangVarsServerBound;
    }

    public CompoundTag serializeNBT() {
        CompoundTag tag = new CompoundTag();
        tag.putString("owner_model_hash", modelHash == null ? "" : modelHash.toString());
        tag.putBoolean("initialized", initialized);

        CompoundTag varsTag = new CompoundTag();
        molangVarsServerBound.object2FloatEntrySet().fastForEach(varsEntry -> {
            varsTag.putFloat(varsEntry.getKey(), varsEntry.getFloatValue());
        });
        tag.put("molang_vars_server_bound", varsTag);

        return tag;
    }

    public void deserializeNBT(CompoundTag nbt) {
        var stored = nbt.getString("owner_model_hash");
        try {
            this.modelHash = stored.isEmpty() ? null : Hash256.parse(stored);
        } catch (IllegalArgumentException ignored) {
            this.modelHash = null;
        }
        this.initialized = nbt.getBoolean("initialized");

        this.molangVarsServerBound.clear();
        var varsTag = nbt.getCompound("molang_vars_server_bound");
        for (var name : varsTag.getAllKeys()) {
            var value = varsTag.getFloat(name);
            this.molangVarsServerBound.put(name, value);
        }
        this.publishedSnapshot = new Object2FloatOpenHashMap<>(this.molangVarsServerBound);
    }
}
