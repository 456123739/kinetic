package com.kinetic.client.model.locator;

import com.kinetic.Kinetic;
import com.kinetic.api.model.v0.ModelKind;
import com.kinetic.api.model.v0.event.RegisterModelLocatorEvent;
import com.kinetic.geckolib3.geo.render.built.GeoLocator;
import com.kinetic.geckolib3.geo.render.built.GeoLocatorType;
import net.minecraft.resources.ResourceLocation;

public class PlayerLocator extends GeoLocatorType {
    private static PlayerLocator INSTANCE;

    public final GeoLocator head = register("Head");
    public final GeoLocator leftHand = register("LeftHandLocator");
    public final GeoLocator rightHand = register("RightHandLocator");
    public final GeoLocator backpack = register("BackpackLocator");
    public final GeoLocator elytra = register("ElytraLocator");
    /**
     * 披风挂点：内置人形模型的 {@code cape} 骨骼，位于两肩之间、身后 {@code 2/16} 格。
     *
     * <p>位置与原版 {@code PlayerModel} 的 {@code cloak} 部件原点一致（原版部件自身再偏移
     * {@code (0,0,2)} 并额外 {@code translate(0,0,0.125)}，合计身后 {@code 0.25} 格）；
     * 这里让挂点承担前一半，原版部件自己带后一半，两层相加正好等于原版位置。
     */
    public final GeoLocator cape = register("cape");
    public final GeoLocator pistol = register("PistolLocator");
    public final GeoLocator rifle = register("RifleLocator");
    public final GeoLocator leftWaist = register("LeftWaistLocator");
    public final GeoLocator rightWaist = register("RightWaistLocator");
    public final GeoLocator leftShoulder = register("LeftShoulderLocator");
    public final GeoLocator rightShoulder = register("RightShoulderLocator");
    public final GeoLocator blade = register("BladeLocator");
    public final GeoLocator sheath = register("SheathLocator");

    @SuppressWarnings("removal")
    private PlayerLocator() {
        super(new ResourceLocation(Kinetic.MOD_ID, "player"));
    }

    public static void init() {
        if (INSTANCE == null) {
            synchronized (PlayerLocator.class) {
                if (INSTANCE == null) {
                    INSTANCE = new PlayerLocator();
                    Kinetic.postEvent(new RegisterModelLocatorEvent(ModelKind.HUMANOID_FULL, INSTANCE::register));
                    INSTANCE.freeze();
                }
            }
        }
    }

    public static PlayerLocator get() {
        if (INSTANCE != null) {
            return INSTANCE;
        }
        throw new IllegalStateException("PlayerLocator has not been initialized");
    }
}
