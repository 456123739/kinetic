package com.kinetic.model.resource.client.render;

import com.kinetic.buffer.ArrayBuffer;
import com.kinetic.format.AssetLoadException;
import com.kinetic.proto.mixel.asset.model.ModelData;
import com.kinetic.proto.mixel.asset.model.data.Animation;
import com.kinetic.proto.mixel.asset.model.data.AnimationControllerFile;
import com.kinetic.util.ProtoUtil;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import us.hebi.quickbuf.ProtoSource;

/** Parses the default definition while retaining animation payloads as individual byte arrays. */
final class ResidentModelDefinitionReader {
    private ResidentModelDefinitionReader() {
    }

    static Definition read(ArrayBuffer payload, PayloadValidator validator) throws IOException {
        var input = ProtoUtil.source(payload);
        var definition = ModelData.newBuilder();
        var animationFiles = new LinkedHashMap<String,
                BakedAnimationCache.ResidentAnimationPayloads>();
        var tag = input.readTag();
        while (tag != 0) {
            switch (tag) {
                case 10 -> input.readMessage(entry -> {
                    readGeometryEntry(entry, definition);
                    return null;
                });
                case 18 -> input.readMessage(entry -> {
                    readAnimationEntry(entry, animationFiles);
                    return null;
                });
                case 26 -> input.readMessage(entry -> {
                    readControllerEntry(entry, definition);
                    return null;
                });
                default -> input.skipField(tag);
            }
            tag = input.readTag();
        }
        input.checkLastTagWas(0);

        var main = BakedAnimationCache.ResidentAnimationPayloads.builder();
        var firstPerson = BakedAnimationCache.ResidentAnimationPayloads.builder();
        for (var entry : animationFiles.entrySet()) {
            for (var name : entry.getValue().names()) {
                var bytes = entry.getValue().payloads().get(name);
                validator.validate(entry.getKey(), name, bytes);
                (entry.getKey().equals("fp_arm") ? firstPerson : main)
                        .addSerialized(name, bytes);
            }
        }
        return new Definition(definition.build(), main.build(), firstPerson.build());
    }

    private static void readGeometryEntry(ProtoSource entry, ModelData.Builder target)
            throws IOException {
        var key = "";
        ByteBuffer value = ByteBuffer.allocate(0);
        var tag = entry.readTag();
        while (tag != 0) {
            switch (tag) {
                case 10 -> key = entry.readString();
                case 18 -> value = entry.readByteBuffer(false, false);
                default -> entry.skipField(tag);
            }
            tag = entry.readTag();
        }
        // The encoded definition is closed immediately after this reader returns; copy the
        // geometry bytes so the compact ModelData never borrows that transient buffer.
        target.putGeoModels(key, value);
    }

    private static void readAnimationEntry(
            ProtoSource entry,
            Map<String, BakedAnimationCache.ResidentAnimationPayloads> target)
            throws IOException {
        var key = "";
        var value = BakedAnimationCache.ResidentAnimationPayloads.builder();
        var tag = entry.readTag();
        while (tag != 0) {
            switch (tag) {
                case 10 -> key = entry.readString();
                case 18 -> entry.readMessage(nested -> {
                    readAnimationFile(nested, value);
                    return null;
                });
                default -> entry.skipField(tag);
            }
            tag = entry.readTag();
        }
        target.put(key, value.build());
    }

    private static void readAnimationFile(ProtoSource input,
                                          BakedAnimationCache.ResidentAnimationPayloads.Builder animations)
            throws IOException {
        var tag = input.readTag();
        while (tag != 0) {
            if (tag == 10) {
                var animation = input.readMessage(Animation::parseFrom);
                try {
                    animations.add(animation);
                } catch (IOException error) {
                    throw error instanceof AssetLoadException ? error
                            : AssetLoadException.content(
                                    "Failed to serialize resident animation: " + animation.name(), error);
                }
            } else {
                input.skipField(tag);
            }
            tag = input.readTag();
        }
    }

    private static void readControllerEntry(ProtoSource entry, ModelData.Builder target)
            throws IOException {
        var key = "";
        var value = AnimationControllerFile.newBuilder();
        var tag = entry.readTag();
        while (tag != 0) {
            switch (tag) {
                case 10 -> key = entry.readString();
                case 18 -> entry.readMessage(nested -> {
                    value.mergeFrom(nested, false);
                    return null;
                });
                default -> entry.skipField(tag);
            }
            tag = entry.readTag();
        }
        target.putAnimationControllers(key, value.build());
    }

    @FunctionalInterface
    interface PayloadValidator {
        void validate(String animationSet, String animationName, byte[] serializedPayload)
                throws IOException;
    }

    record Definition(ModelData geometryAndControllers,
                      BakedAnimationCache.ResidentAnimationPayloads mainAnimations,
                      BakedAnimationCache.ResidentAnimationPayloads firstPersonAnimations) {
    }
}
