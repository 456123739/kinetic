package com.kinetic.client.controller.collections;

import com.kinetic.client.animation.condition.ConditionArmor;
import com.kinetic.client.animation.predicate.*;
import com.kinetic.client.compat.carryon.CarryOnCompat;
import com.kinetic.client.compat.parcool.ParCoolCompat;
import com.kinetic.client.controller.*;
import com.kinetic.client.entity.CustomPlayerEntity;
import com.kinetic.client.entity.IPreviewEntity;
import com.kinetic.model.resource.client.CommonAsset;
import com.kinetic.model.resource.client.PlayerModelResources;
import com.kinetic.geckolib3.core.builder.Animation;
import com.kinetic.geckolib3.core.builder.controller.AnimationControllerData;
import com.kinetic.geckolib3.core.controller.CodedAnimationController;
import com.kinetic.geckolib3.core.controller.HybridAnimationController;
import com.kinetic.geckolib3.core.controller.IAnimationController;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMap;
import net.minecraft.world.entity.EquipmentSlot;
import org.apache.commons.lang3.function.TriFunction;

import java.util.function.BiFunction;
import java.util.function.Consumer;

public class PlayerControllerCollection {
    private static final AnimationControllerCollection<CustomPlayerEntity, PlayerModelResources> COLLECTION = new AnimationControllerCollection<>();
    private static final String CATEGORY = "player";
    public static final String CAP_CONTROLLER = String.format("%s.%s", CATEGORY, "cap");

    @SuppressWarnings("rawtypes,unchecked,deprecation")
    private static void init() {
        parallel("pre_parallel", (name, entity, anim) ->
                new HybridAnimationController(entity, name, 0, anim != null ? new ParallelPredicate(anim) : EmptyPredicate.INSTANCE));

        ParCoolCompat.animationPredicate().ifPresent(func ->
                simple("parcool", func));
        simple("vehicle", (name, entity) -> new HybridAnimationController(entity, name, 0.1f, new VehiclePredicate()));

        multi("pre_main", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));
        simple("main", (name, entity) -> new HybridAnimationController(entity, name, 0.1f, new PlayerMainPredicate()));
        multi("post_main", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));

        multi("pre_hold", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));
        simple("hold_offhand", (name, entity) -> new HybridAnimationController(entity, name, 0.1f, new OffhandPredicate()));
        simple("hold_mainhand", (name, entity) -> new HybridAnimationController(entity, name, 0.1f, new MainhandPredicate()));
        multi("post_hold", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));

        if (GunFirePredicate.available()) {
            simple("fire", (name, entity) -> new HybridAnimationController(entity, name, 0f, new GunFirePredicate()));
        }

        multi("pre_swing", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));
        simple("swing", (name, entity) -> new HybridAnimationController(entity, name, 0, new SwingPredicate()));
        multi("post_swing", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));

        multi("pre_use", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));
        simple("use", (name, entity) -> new HybridAnimationController(entity, name, 0.1f, new UsePredicate()));
        multi("post_use", (name, entity) -> new HybridAnimationController(entity, name, 0, new EmptyPredicate()));

        // 匍匐侧躺：必须排在 use/swing 之后——它在同一帧里最后写躯干/头/手臂，
        // 才能把"站姿动画 + 躺姿身体"顶成侧躺姿态（见 ProneAction / PronePredicate）。
        //
        // 频道自身**不做**过渡（0）：平滑完全由 kinetic.prone_roll 提供，每个通道都写成
        // bone_rot*(1-roll) + 目标*roll，所以 roll=0 时这一帧逐位等于底层动画，频道怎么切入切出
        // 都不会有跳变。反过来，频道再来一份 2 tick 淡入会与 roll 叠加：玩家在站姿里做动作、
        // 途中趴下时 roll 已经是 1，却还要再等 0.1s 让频道混进来——这就是"趴下了还在慢慢翻"的观感。
        simple("prone", (name, entity) -> new HybridAnimationController(entity, name, 0f, new PronePredicate()));

        simple("passenger", (name, entity) -> new HybridAnimationController(entity, name, 0.1f, new PassengerPredicate()));
        CarryOnCompat.animationPredicate().ifPresent(func ->
                simple("carry_on", func));

        // 下面不需要自定义动画控制器
        simple("cap", (name, entity) -> new CodedAnimationController(entity, name, 0, new CapPredicate()));
        simple("gui_hover", true, (name, entity) -> new CodedAnimationController(entity, name, 0, new HoverPredicate()));
        simple("gui_focus", true, (name, entity) -> new CodedAnimationController(entity, name, 0, new FocusPredicate()));

        parallel("parallel", (name, entity, anim) ->
                new HybridAnimationController(entity, name, 0, anim != null ? new ParallelPredicate(anim) : EmptyPredicate.INSTANCE, true));

        armor("armor", (name, entity, slot) -> new HybridAnimationController(entity, name, 0, new ArmorPredicate(slot)));
    }

    public static Consumer<CustomPlayerEntity> build(PlayerModelResources model, CommonAsset assets) {
        COLLECTION.initialize(PlayerControllerCollection::init);
        return COLLECTION.build(model, assets);
    }

    private static void simple(String name, BiFunction<String, CustomPlayerEntity, IAnimationController<CustomPlayerEntity>> simpleFactory) {
        simple(name, false, simpleFactory);
    }

    private static void simple(String name, boolean guiOnly, BiFunction<String, CustomPlayerEntity, IAnimationController<CustomPlayerEntity>> simpleFactory) {
        var controllerName = String.format("%s.%s", CATEGORY, name);
        ControllerDiscovery<CustomPlayerEntity, PlayerModelResources> discovery = (model, asset) -> (animatable, consumer) -> {
            consumer.accept(simpleFactory.apply(controllerName, animatable));
        };
        if (guiOnly) {
            discovery = discovery.withCondition(entity -> entity instanceof IPreviewEntity);
        }
        COLLECTION.add(discovery);
    }

    private static void multi(String regex, BiFunction<String, CustomPlayerEntity, IAnimationController<CustomPlayerEntity>> controllerFunc) {
        COLLECTION.add(new MultiControllerDiscovery<>(CATEGORY, regex, Adapter.INSTANCE, controllerFunc));
    }

    private static void single(String name, String[] animations, boolean hybrid, BiFunction<String, CustomPlayerEntity, IAnimationController<CustomPlayerEntity>> controllerFunc) {
        COLLECTION.add(new SingleControllerDiscovery<>(CATEGORY, name, animations, hybrid, Adapter.INSTANCE, controllerFunc));
    }

    private static void parallel(String name, TriFunction<String, CustomPlayerEntity, String, IAnimationController<CustomPlayerEntity>> controllerFunc) {
        COLLECTION.add(new ParallelControllerDiscovery<>(CATEGORY, name, true, Adapter.INSTANCE, controllerFunc));
    }

    private static void armor(String name, TriFunction<String, CustomPlayerEntity, EquipmentSlot, IAnimationController<CustomPlayerEntity>> controllerFunc) {
        COLLECTION.add(new ArmorControllerDiscovery<>(CATEGORY, name, Adapter.INSTANCE, controllerFunc));
    }

    private static class Adapter implements ResourceAdapter<PlayerModelResources> {
        static final Adapter INSTANCE = new Adapter();

        @Override
        public Object2ReferenceMap<String, AnimationControllerData> getControllers(PlayerModelResources model, CommonAsset assets) {
            return model.animationControllers();
        }

        @Override
        public Object2ReferenceMap<String, Animation> getAnimations(PlayerModelResources model, CommonAsset assets) {
            return model.animations();
        }

        @Override
        public boolean hasAnimation(PlayerModelResources model, CommonAsset assets, String name) {
            return model.animations().hasName(name);
        }

        @Override
        public ConditionArmor getArmorCondition(PlayerModelResources model, CommonAsset assets) {
            return model.conditionManager().getArmor();
        }
    }
}
