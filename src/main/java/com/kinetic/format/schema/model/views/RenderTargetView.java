package com.kinetic.format.schema.model.views;

import com.kinetic.buffer.ArrayBuffer;
import com.kinetic.buffer.BufferType;
import com.kinetic.format.schema.file.AssetFileView;
import com.kinetic.format.schema.file.ChunkDataSource;
import com.kinetic.format.schema.file.PBRImageSources;
import com.kinetic.proto.mixel.asset.model.ModelData;
import com.kinetic.proto.mixel.manifest.asset.PBRTextureSet;
import com.kinetic.proto.mixel.manifest.asset.RenderTarget;
import com.kinetic.proto.mixel.manifest.asset.RenderTargetKind;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Read-only access to one independently distributable render target. */
public final class RenderTargetView {
    private final AssetFileView fileView;
    private final RenderTarget descriptor;
    private final Map<String, PBRTextureSet> textures;

    public RenderTargetView(AssetFileView fileView, RenderTarget descriptor) {
        this.fileView = fileView;
        this.descriptor = descriptor;
        var values = new LinkedHashMap<String, PBRTextureSet>();
        if (!descriptor.textures().isEmpty()) {
            descriptor.textures().forEach(values::put);
        }
        this.textures = Map.copyOf(values);
    }

    public String id() {
        return descriptor.targetId();
    }

    public RenderTargetKind kind() {
        return descriptor.kind();
    }

    public List<String> matches() {
        var values = new ArrayList<String>();
        if (!descriptor.match().isEmpty()) {
            descriptor.match().forEach(values::add);
        }
        return List.copyOf(values);
    }

    public Set<String> getTextureNames() {
        return textures.keySet();
    }

    public PBRTextureSet textureDescriptor(String name) throws FileNotFoundException {
        var value = textures.get(name);
        if (value == null) {
            throw new FileNotFoundException("Render target " + id() + " contains no texture named " + name);
        }
        return value;
    }

    public ModelData readDefinition(BooleanSupplier cancelled,
                                                        ChunkDataSource source) throws IOException {
        return fileView.readProtoBlob(cancelled, source, descriptor.blobId(),
                ModelData::parseFrom);
    }

    /**
     * Returns the encoded definition for callers that can parse only the fields they need.
     * The caller owns the returned buffer and must close it.
     */
    public ArrayBuffer readDefinitionPayload(BooleanSupplier cancelled,
                                             ChunkDataSource source) throws IOException {
        var payload = fileView.readBlobPayload(cancelled, source, descriptor.blobId(),
                BufferType.ARRAY);
        if (!(payload instanceof ArrayBuffer array)) {
            payload.close();
            throw new IOException("Model definition payload is not array-backed");
        }
        return array;
    }

    public PBRImageSources textureSources(ChunkDataSource source, String textureName)
            throws IOException {
        return fileView.textureSources(source, textureDescriptor(textureName));
    }

    public PBRImageSources textureSources(BooleanSupplier cancelled, ChunkDataSource source,
                                          String textureName) throws IOException {
        return fileView.textureSources(cancelled, source, textureDescriptor(textureName));
    }

    public RenderTarget descriptor() {
        return descriptor;
    }
}
