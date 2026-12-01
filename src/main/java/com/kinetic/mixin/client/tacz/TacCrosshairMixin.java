package com.kinetic.mixin.client.tacz;

import com.kinetic.client.compat.realcamera.TacCrosshairCalibration;
import net.minecraft.client.gui.GuiGraphics;
import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 只移动 TaCZ 自己画的准星，不改变任何弹道或真实相机的相机位姿。
 *
 * <p>真实相机接管相机后，屏幕中心不再等于从玩家眼睛出发的弹道方向；TaCZ 的准星仍画在中心，
 * 于是腰射时准星看起来偏了。这里按当前相机投影，把 TaCZ 准星平移到玩家弹道方向的实际屏幕位置。
 *
 * <p>目标类只会在 TaCZ 存在时由 {@code MixinTweaker} 加进配置；KINETIC 不硬依赖 TaCZ。
 */
@Mixin(targets = "com.tacz.guns.client.event.RenderCrosshairEvent", remap = false)
public class TacCrosshairMixin {
    @Unique
    private static boolean kinetic$shifted;

    @Inject(method = "renderCrosshair(Lnet/minecraft/client/gui/GuiGraphics;Lcom/mojang/blaze3d/platform/Window;)V",
            at = @At("HEAD"), remap = false, require = 0)
    private static void kinetic$shiftCrosshair(GuiGraphics graphics, Window window,
                                               CallbackInfo callback) {
        kinetic$shifted = TacCrosshairCalibration.push(graphics);
    }

    @Inject(method = "renderCrosshair(Lnet/minecraft/client/gui/GuiGraphics;Lcom/mojang/blaze3d/platform/Window;)V",
            at = @At("RETURN"), remap = false, require = 0)
    private static void kinetic$restoreCrosshair(GuiGraphics graphics, Window window,
                                                 CallbackInfo callback) {
        if (kinetic$shifted) {
            kinetic$shifted = false;
            TacCrosshairCalibration.pop(graphics);
        }
    }
}
