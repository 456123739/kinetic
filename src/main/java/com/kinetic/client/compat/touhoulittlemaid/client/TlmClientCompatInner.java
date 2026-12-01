package com.kinetic.client.compat.touhoulittlemaid.client;

/*
 * 本文件出现的 Ysm / YSM 拼写属于 TouhouLittleMaid 的公开 API
 * （com.github.tartaricacid.touhoulittlemaid.* 下的类型、字段与方法），
 * 不是本模组自己的命名。引用第三方 API 必须逐字保留其拼写，改成 Kinetic
 * 会导致 NoClassDefFoundError / NoSuchFieldError / NoSuchMethodError。
 */

import com.kinetic.client.compat.touhoulittlemaid.capability.KineticMaidCapabilityProvider;
import com.kinetic.client.compat.touhoulittlemaid.client.event.SyncCapability;
import com.kinetic.client.compat.touhoulittlemaid.client.event.UpdateRemoteStruct;
import com.kinetic.client.compat.touhoulittlemaid.client.event.KineticMaidTickEvent;
import com.kinetic.client.compat.touhoulittlemaid.client.render.CustomKineticMaidRenderer;
import com.kinetic.Kinetic;
import com.kinetic.client.animation.molang.CustomMolangParser;
import com.kinetic.geckolib3.core.molang.value.IValue;
import com.kinetic.molang.parser.ParseException;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.entity.item.EntityChair;
import com.github.tartaricacid.touhoulittlemaid.entity.item.EntitySit;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.IGeoEntityRenderer;
import com.github.tartaricacid.touhoulittlemaid.item.ItemHakureiGohei;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.common.MinecraftForge;
import org.apache.commons.lang3.StringUtils;

@OnlyIn(Dist.CLIENT)
public class TlmClientCompatInner {
    private static CustomKineticMaidRenderer customKineticMaidRenderer;

    static void registerEvent() {
        // 模型选择界面（含女仆子类）已按产品要求整体删除，不再存在对应事件或界面。
        MinecraftForge.EVENT_BUS.register(new SyncCapability());
        MinecraftForge.EVENT_BUS.register(new KineticMaidTickEvent());
        MinecraftForge.EVENT_BUS.register(new UpdateRemoteStruct());
    }

    @SuppressWarnings("all")
    static void registerKineticEntityMaidRenderer() {
        EntityMaidRenderer.YSM_ENTITY_MAID_RENDERER = (manager) -> (IGeoEntityRenderer) (customKineticMaidRenderer = new CustomKineticMaidRenderer(manager));
    }

    static boolean isMaid(Entity entity) {
        return entity instanceof EntityMaid;
    }

    static void handleExecuteMolang(Entity entity, String expression) {
        if (!(entity instanceof EntityMaid maid) || !maid.isYsmModel()) {
            return;
        }
        maid.getCapability(KineticMaidCapabilityProvider.CAP).ifPresent(capability -> {
            try {
                IValue value = CustomMolangParser.parseSingleExpressionUnsafe(expression);
                capability.executeMolangExp(value, true, false, null);
            } catch (ParseException error) {
                Kinetic.LOGGER.error("Failed to execute molang " + expression, error);
            }
        });
    }

    static boolean hasMaidCap(Entity entity) {
        if (entity instanceof EntityMaid maid) {
            return maid.getCapability(KineticMaidCapabilityProvider.CAP).isPresent() && maid.isYsmModel();
        }
        return false;
    }

    static void releaseAnimatable(Entity entity) {
        if (entity instanceof EntityMaid maid) {
            maid.getCapability(KineticMaidCapabilityProvider.CAP)
                    .ifPresent(capability -> capability.reset());
        }
    }

    static boolean isChair(Entity entity) {
        return entity instanceof EntityChair;
    }

    static boolean isSit(Entity entity) {
        return entity instanceof EntitySit;
    }

    static String getChairId(Entity entity) {
        if (entity instanceof EntityChair chair) {
            return chair.getModelId();
        }
        return StringUtils.EMPTY;
    }

    static boolean maidIsFishing(LivingEntity entity) {
        return entity instanceof EntityMaid maid && maid.fishing != null;
    }

    static void markTacGunAnimationNeedReload(LivingEntity entity) {
        entity.getCapability(KineticMaidCapabilityProvider.CAP).ifPresent(cap -> {
            cap.setTacGunAnimationNeedReload(true);
        });
    }

    static boolean isGohei(Item item) {
        return item instanceof ItemHakureiGohei;
    }

    static CustomKineticMaidRenderer getRenderer() {
        return customKineticMaidRenderer;
    }
}
