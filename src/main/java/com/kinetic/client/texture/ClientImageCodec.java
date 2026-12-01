package com.kinetic.client.texture;

import com.kinetic.mixin.client.NativeImageAccessor;
import com.kinetic.natives.image.Image;
import com.kinetic.natives.image.ImageEncoder;
import com.kinetic.natives.image.ImageSource;
import com.kinetic.natives.render.NativeBakedModel;
import com.kinetic.proto.mixel.asset.model.data.GeoModel;
import com.mojang.blaze3d.platform.NativeImage;

import java.io.IOException;

/** Client-only bridge between shared encoded images and Minecraft NativeImage. */
public final class ClientImageCodec {
    private ClientImageCodec() {
    }

    public static NativeImage decode(ImageSource source) throws IOException {
        try (var image = source.open()) {
            return decode(image);
        }
    }

    public static NativeImage decode(Image image) throws IOException {
        var pixels = new NativeImage(NativeImage.Format.RGBA, image.width(), image.height(), false);
        try {
            var accessor = (NativeImageAccessor) (Object) pixels;
            image.decodeTo(accessor.kinetic$pixels(), accessor.kinetic$size(), pixels);
            return pixels;
        } catch (RuntimeException | Error | IOException failure) {
            pixels.close();
            throw failure;
        }
    }

    public static Image encodeLossy(NativeImage image, int maxWidth, int maxHeight)
            throws IOException {
        var accessor = requireRgba(image);
        return ImageEncoder.encodeLossy(accessor.kinetic$pixels(), image,
                image.getWidth(), image.getHeight(), maxWidth, maxHeight);
    }

    public static Image encodeLossless(NativeImage image) throws IOException {
        var accessor = requireRgba(image);
        return ImageEncoder.encodeLossless(accessor.kinetic$pixels(), image,
                image.getWidth(), image.getHeight());
    }

    public static NativeBakedModel.BakeResult bake(GeoModel model, NativeImage texture,
                                                    int originVersion, boolean forceCulling,
                                                    boolean forceTranslucent, boolean hasPbr)
            throws IOException {
        var accessor = requireRgba(texture);
        return NativeBakedModel.bake(model, accessor.kinetic$pixels(), texture,
                texture.getWidth(), texture.getHeight(), originVersion,
                forceCulling, forceTranslucent, hasPbr);
    }

    private static NativeImageAccessor requireRgba(NativeImage image) {
        if (image.format() != NativeImage.Format.RGBA) {
            throw new UnsupportedOperationException("Image format not supported");
        }
        return (NativeImageAccessor) (Object) image;
    }
}
