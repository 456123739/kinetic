package com.kinetic.format.parser;

import com.google.gson.JsonParser;
import com.kinetic.buffer.ArrayBuffer;
import com.kinetic.buffer.NativeBuffer;
import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.geckolib3.geo.render.built.RagdollTestLocator;
import com.kinetic.natives.render.NativeBakedModel;
import com.kinetic.proto.mixel.asset.model.data.Bone;
import com.kinetic.proto.mixel.asset.model.data.CubeLegacy;
import com.kinetic.proto.mixel.asset.model.data.Cubes;
import com.kinetic.proto.mixel.asset.model.data.GeoProperties;
import com.kinetic.util.ProtoUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/** Loads the real built-in player skeleton/pivots and a valid native bake for offline state tests. */
public final class RagdollModelFixture {
    private static final int TEXTURE_SIZE = 64;
    private static final int MODEL_UNITS_PER_BLOCK = 16;
    private static final int ORIGIN_VERSION = 29;

    private RagdollModelFixture() {
    }

    public static GeoModel load(Path modelPath) throws IOException {
        var root = JsonParser.parseString(Files.readString(modelPath)).getAsJsonObject();
        var geometry = root.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject();
        var bones = geometry.getAsJsonArray("bones");
        var cubes = Cubes.newBuilder();
        for (int index = 0; index < bones.size(); index++) {
            cubes.addCubesLegacy(box(index));
        }
        var proto = com.kinetic.proto.mixel.asset.model.data.GeoModel.newBuilder()
                .setProperties(GeoProperties.newBuilder()
                        .setTextureWidth(TEXTURE_SIZE).setTextureHeight(TEXTURE_SIZE).build())
                .setCubes(ByteBuffer.wrap(ProtoUtil.serializeToArray(cubes.build())));
        for (var element : bones) {
            var bone = element.getAsJsonObject();
            var pivot = bone.getAsJsonArray("pivot");
            var builder = Bone.newBuilder()
                    .setName(bone.get("name").getAsString())
                    .addPivot(pivot.get(0).getAsFloat())
                    .addPivot(pivot.get(1).getAsFloat())
                    .addPivot(pivot.get(2).getAsFloat())
                    .addRotate(0f).addRotate(0f).addRotate(0f)
                    .setCubeCount(1);
            if (bone.has("parent") && !bone.get("parent").isJsonNull()) {
                builder.setParent(bone.get("parent").getAsString());
            }
            proto.addBones(builder.build());
        }
        var model = proto.build();
        return new GeoModel("ragdoll-test:" + modelPath.getFileName(), model,
                RagdollTestLocator.type(), bake(model, model.bones().size()));
    }

    private static NativeBakedModel.ReadResult bake(
            com.kinetic.proto.mixel.asset.model.data.GeoModel model, int boneCount) throws IOException {
        var texture = NativeBuffer.allocate(TEXTURE_SIZE * TEXTURE_SIZE * 4);
        try (var modelData = ArrayBuffer.allocate(model.getSerializedSize())) {
            model.writeTo(ProtoUtil.sink(modelData));
            org.lwjgl.system.MemoryUtil.memSet(texture.ptr(), 0xff, texture.size());
            var baked = NativeBakedModel.bake(modelData, boneCount, texture,
                    TEXTURE_SIZE, TEXTURE_SIZE, ORIGIN_VERSION, false);
            try (var bakedData = baked.bakedData()) {
                return NativeBakedModel.read(bakedData, boneCount);
            }
        } finally {
            texture.close();
        }
    }

    private static final int[][] FACE_VERTICES = {
            {4, 3, 1, 2}, {7, 8, 6, 5}, {3, 7, 5, 1},
            {8, 4, 2, 6}, {4, 8, 7, 3}, {1, 5, 6, 2},
    };
    private static final int[][] FACE_NORMALS = {
            {-1, 0, 0}, {1, 0, 0}, {0, 0, -1}, {0, 0, 1}, {0, 1, 0}, {0, -1, 0},
    };

    private static CubeLegacy box(int index) {
        var sizeX = 2 + index % 2;
        var sizeY = 2 + (index / 2) % 2;
        var sizeZ = 1 + index % 3;
        var originX = -(sizeX / 2f);
        var originZ = -(sizeZ / 2f);
        var x = sizeX / (float) MODEL_UNITS_PER_BLOCK;
        var y = sizeY / (float) MODEL_UNITS_PER_BLOCK;
        var z = sizeZ / (float) MODEL_UNITS_PER_BLOCK;

        var u = (index * 3) % 32;
        var v = (index * 5) % 32;
        var uvCorners = new float[][]{
                {u + z, v + z + y}, {u + z, v + z},
                {u + z + x, v + z + y}, {u + z + x, v + z},
                {u, v + z + y}, {u, v + z},
                {u + z + x, v}, {u + z, v},
        };

        var positions = new float[8 * 3];
        for (var vertex = 0; vertex < 8; vertex++) {
            var px = originX + ((vertex & 1) != 0 ? sizeX : 0);
            var py = (vertex & 2) != 0 ? sizeY : 0;
            var pz = originZ + ((vertex & 4) != 0 ? sizeZ : 0);
            positions[vertex * 3] = px / MODEL_UNITS_PER_BLOCK;
            positions[vertex * 3 + 1] = py / MODEL_UNITS_PER_BLOCK;
            positions[vertex * 3 + 2] = pz / MODEL_UNITS_PER_BLOCK;
        }

        var cube = CubeLegacy.newBuilder().setFaceCount(6);
        for (var value : positions) {
            cube.addPos(value);
        }
        for (var face = 0; face < 6; face++) {
            for (var corner = 0; corner < 4; corner++) {
                var vertex = FACE_VERTICES[face][corner] - 1;
                cube.addPosIndices(vertex);
                cube.addUv(uvCorners[vertex][0] / TEXTURE_SIZE);
                cube.addUv(uvCorners[vertex][1] / TEXTURE_SIZE);
                cube.addUvIndices(vertex);
            }
            cube.addNormal(FACE_NORMALS[face][0]);
            cube.addNormal(FACE_NORMALS[face][1]);
            cube.addNormal(FACE_NORMALS[face][2]);
        }
        return cube.build();
    }
}
