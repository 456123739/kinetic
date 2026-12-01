package com.kinetic.client.compat.realcamera;

import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * TaCZ 腰射准星校准。
 *
 * <p>真实相机只移动相机；TaCZ 的弹道仍从玩家眼睛出发，因此相机偏移后屏幕中心不再等于弹道线。
 * 这里把玩家当前瞄准方向上的点投影到相机画面，输出准星应平移的 GUI 像素。只有真实相机确实
 * 接管相机、且本地玩家存在时才生效；其它情况返回零，不改变原版/TaCZ 的准星。
 *
 * <p>本类不引用 TaCZ 类型；TaCZ 的 mixin 只在模组存在时由 Mixin 插件装载。
 */
public final class TacCrosshairCalibration {
    /** 没有命中方块时，用这个距离上的弹道点做方向校准。 */
    private static final double FALLBACK_DISTANCE = 64.0;
    /** 贴脸的命中点会把准星推得过远；小于这个距离时改用远处的方向点。 */
    private static final double MIN_TARGET_DISTANCE_SQR = 4.0;

    private TacCrosshairCalibration() {
    }

    /** @return {@code {x, y}} GUI 像素偏移；不适用时 {@code {0, 0}}。 */
    public static float[] offset(Minecraft minecraft, float partialTick) {
        try {
            return offsetUnchecked(minecraft, partialTick);
        } catch (Throwable failure) {
            // 这是纯展示校准，绝不能让兼容层的异常冒进 TaCZ 的准星渲染。
            return new float[]{0f, 0f};
        }
    }

    private static float[] offsetUnchecked(Minecraft minecraft, float partialTick) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null
                || !RealCameraCompat.isActive()) {
            return new float[]{0f, 0f};
        }
        // 只校准腰射。开镜时 TaCZ 的瞄具应对准屏幕中心，不能再按腰射弹道平移。
        var operator = IClientPlayerGunOperator.fromLocalPlayer(minecraft.player);
        if (operator != null && operator.getClientAimingProgress(partialTick) > 0.1f) {
            return new float[]{0f, 0f};
        }
        var camera = minecraft.gameRenderer.getMainCamera();
        var cameraPosition = camera.getPosition();
        var eye = minecraft.player.getEyePosition(partialTick);
        var look = minecraft.player.getViewVector(partialTick);
        var target = aimPoint(minecraft, eye, look, cameraPosition);
        // GameRenderer#getFov 是私有的；基础 FOV 与疾跑修正的差异只会让校准量略小，
        // 不会改变方向或符号。真实相机的动态准星同样以当前投影为准，这里保持同源。
        var projection = minecraft.gameRenderer.getProjectionMatrix(
                minecraft.options.fov().get());
        var window = minecraft.getWindow();
        return CrosshairMath.offset(
                new Vector3f((float) cameraPosition.x, (float) cameraPosition.y,
                        (float) cameraPosition.z),
                camera.getLookVector(),
                camera.getUpVector(),
                camera.getLeftVector(),
                new Vector3f((float) target.x, (float) target.y, (float) target.z),
                projection,
                window.getGuiScaledWidth(), window.getGuiScaledHeight());
    }

    /** 在 TaCZ 画准星前压入校准平移；返回是否真的压入，供 RETURN 时配对弹出。 */
    public static boolean push(net.minecraft.client.gui.GuiGraphics graphics) {
        if (graphics == null) {
            return false;
        }
        var minecraft = Minecraft.getInstance();
        var offset = offset(minecraft, minecraft.getFrameTime());
        if (offset[0] == 0f && offset[1] == 0f) {
            return false;
        }
        graphics.pose().pushPose();
        graphics.pose().translate(offset[0], offset[1], 0f);
        return true;
    }

    public static void pop(net.minecraft.client.gui.GuiGraphics graphics) {
        if (graphics != null) {
            graphics.pose().popPose();
        }
    }

    private static Vec3 aimPoint(Minecraft minecraft, Vec3 eye, Vec3 look, Vec3 cameraPosition) {
        var hit = minecraft.hitResult;
        if (hit != null && hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
            var location = hit.getLocation();
            if (location.distanceToSqr(cameraPosition) > MIN_TARGET_DISTANCE_SQR) {
                return location;
            }
        }
        return eye.add(look.scale(FALLBACK_DISTANCE));
    }

}
